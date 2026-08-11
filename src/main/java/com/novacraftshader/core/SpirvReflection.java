package com.novacraftshader.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Reads the binding contract back out of compiled SPIR-V.
 *
 * <p>A compute pipeline has to agree with its shader about how many storage
 * buffers there are, which binding each occupies, how big the push constant
 * block is, and how large a workgroup is. Every one of those is stated twice --
 * once in the GLSL and once in the Java that sets the pipeline up -- and
 * nothing checks that the two agree.
 *
 * <p>When they disagree, the failure is silent. A descriptor that is never
 * written reads as zeros; a dispatch sized for the wrong workgroup either
 * skips work or runs off the end. Validation Layers catch some of it, but they
 * are unavailable on macOS, which is where this is developed.
 *
 * <p>So the contract is read from the binary that will actually run, and
 * checked against what the caller declared. Mismatches become errors at
 * pipeline creation instead of wrong numbers much later.
 *
 * <p>This parses only what that check needs. SPIR-V is a flat stream of
 * instructions and the interesting ones are few: decorations that assign
 * descriptor sets and bindings, the variables they decorate, the storage class
 * of those variables' types, and the execution mode carrying the local size.
 */
public final class SpirvReflection {

    private static final Logger LOGGER = LoggerFactory.getLogger(SpirvReflection.class);

    private static final int MAGIC = 0x07230203;
    private static final int HEADER_WORDS = 5;

    // The handful of opcodes this needs. SPIR-V has hundreds; the rest are
    // skipped by their length, which every instruction carries.
    private static final int OP_ENTRY_POINT = 15;
    private static final int OP_EXECUTION_MODE = 16;
    private static final int OP_TYPE_POINTER = 32;
    private static final int OP_VARIABLE = 59;
    private static final int OP_DECORATE = 71;

    private static final int DECORATION_BINDING = 33;
    private static final int DECORATION_DESCRIPTOR_SET = 34;

    private static final int STORAGE_CLASS_UNIFORM = 2;
    private static final int STORAGE_CLASS_PUSH_CONSTANT = 9;
    private static final int STORAGE_CLASS_STORAGE_BUFFER = 12;

    private static final int EXECUTION_MODE_LOCAL_SIZE = 17;

    private SpirvReflection() {}

    /**
     * A resource the shader expects to be bound.
     *
     * @param set     descriptor set index
     * @param binding binding index within the set
     * @param kind    what sort of resource it is
     */
    public record Binding(int set, int binding, Kind kind) implements Comparable<Binding> {

        @Override
        public int compareTo(Binding other) {
            return set != other.set
                    ? Integer.compare(set, other.set)
                    : Integer.compare(binding, other.binding);
        }

        @Override
        public String toString() {
            return "set=" + set + " binding=" + binding + " (" + kind + ")";
        }
    }

    /** The resource kinds this reflector distinguishes. */
    public enum Kind {
        /** {@code buffer} block: a storage buffer. */
        STORAGE_BUFFER,
        /** {@code uniform} block. */
        UNIFORM_BUFFER,
        /** Something bound that is neither, such as an image or sampler. */
        OTHER
    }

    /**
     * What a shader binary says about itself.
     *
     * @param entryPoints      declared entry point names
     * @param bindings         every bound resource, ordered by set then binding
     * @param hasPushConstants whether a push constant block is declared
     * @param localSize        workgroup size, when an execution mode declares one
     */
    public record Contract(List<String> entryPoints,
                           List<Binding> bindings,
                           boolean hasPushConstants,
                           int[] localSize) {

        public Contract {
            entryPoints = List.copyOf(entryPoints);
            bindings = List.copyOf(bindings);
        }

        /** Bindings in descriptor set 0 that are storage buffers. */
        public List<Binding> storageBuffers() {
            return bindings.stream()
                    .filter(b -> b.set() == 0 && b.kind() == Kind.STORAGE_BUFFER)
                    .toList();
        }

        /** Total workgroup invocations, or 0 when no local size was declared. */
        public int workgroupInvocations() {
            return localSize == null ? 0 : localSize[0] * localSize[1] * localSize[2];
        }

        public String describeLocalSize() {
            return localSize == null
                    ? "unknown"
                    : localSize[0] + "x" + localSize[1] + "x" + localSize[2];
        }
    }

    /**
     * Read the contract from a SPIR-V binary.
     *
     * @param spirv the bytecode
     * @return the contract, or empty when the binary could not be parsed
     */
    public static Optional<Contract> reflect(byte[] spirv) {
        if (spirv == null || spirv.length < HEADER_WORDS * 4 || spirv.length % 4 != 0) {
            LOGGER.warn("SPIR-V is {} bytes, which is not a whole number of words",
                    spirv == null ? 0 : spirv.length);
            return Optional.empty();
        }

        ByteBuffer buffer = ByteBuffer.wrap(spirv).order(ByteOrder.LITTLE_ENDIAN);
        int magic = buffer.getInt(0);
        if (magic != MAGIC) {
            // A big-endian module is legal but nothing produces one here, and
            // guessing would hide a genuinely corrupt binary.
            LOGGER.warn("Not SPIR-V: magic is 0x{} rather than 0x{}",
                    Integer.toHexString(magic), Integer.toHexString(MAGIC));
            return Optional.empty();
        }

        int[] words = new int[spirv.length / 4];
        buffer.asIntBuffer().get(words);

        try {
            return Optional.of(parse(words));
        } catch (RuntimeException e) {
            LOGGER.warn("SPIR-V reflection failed: {}", e.toString());
            return Optional.empty();
        }
    }

    private static Contract parse(int[] words) {
        List<String> entryPoints = new ArrayList<>();
        // Decorations arrive before the variables they describe, so they are
        // collected by result id and joined up at the end.
        Map<Integer, Integer> setById = new HashMap<>();
        Map<Integer, Integer> bindingById = new HashMap<>();
        Map<Integer, Integer> storageClassByPointerType = new HashMap<>();
        Map<Integer, Integer> pointerTypeByVariable = new LinkedHashMap<>();
        boolean hasPushConstants = false;
        int[] localSize = null;

        int index = HEADER_WORDS;
        while (index < words.length) {
            int opcode = words[index] & 0xFFFF;
            int length = (words[index] >>> 16) & 0xFFFF;
            if (length == 0) {
                throw new IllegalStateException("zero-length instruction at word " + index);
            }

            switch (opcode) {
                case OP_ENTRY_POINT -> {
                    // words: opcode, execution model, entry id, name...
                    entryPoints.add(readString(words, index + 3, index + length));
                }
                case OP_EXECUTION_MODE -> {
                    if (length >= 6 && words[index + 2] == EXECUTION_MODE_LOCAL_SIZE) {
                        localSize = new int[]{
                                words[index + 3], words[index + 4], words[index + 5]};
                    }
                }
                case OP_DECORATE -> {
                    int target = words[index + 1];
                    int decoration = words[index + 2];
                    if (decoration == DECORATION_DESCRIPTOR_SET && length >= 4) {
                        setById.put(target, words[index + 3]);
                    } else if (decoration == DECORATION_BINDING && length >= 4) {
                        bindingById.put(target, words[index + 3]);
                    }
                }
                case OP_TYPE_POINTER -> {
                    // words: opcode, result id, storage class, type id
                    storageClassByPointerType.put(words[index + 1], words[index + 2]);
                }
                case OP_VARIABLE -> {
                    // words: opcode, result type id, result id, storage class
                    int storageClass = words[index + 3];
                    pointerTypeByVariable.put(words[index + 2], storageClass);
                    if (storageClass == STORAGE_CLASS_PUSH_CONSTANT) {
                        hasPushConstants = true;
                    }
                }
                default -> { /* not needed; skipped by length */ }
            }

            index += length;
        }

        Map<Binding, Boolean> ordered = new TreeMap<>();
        for (Map.Entry<Integer, Integer> entry : pointerTypeByVariable.entrySet()) {
            int id = entry.getKey();
            Integer set = setById.get(id);
            Integer binding = bindingById.get(id);
            if (set == null || binding == null) {
                continue;
            }
            ordered.put(new Binding(set, binding, kindOf(entry.getValue())), Boolean.TRUE);
        }

        return new Contract(entryPoints, new ArrayList<>(ordered.keySet()),
                hasPushConstants, localSize);
    }

    /**
     * Map a storage class to a resource kind.
     *
     * <p>Vulkan GLSL compiled for 1.0 puts storage buffers in the Uniform
     * storage class with a BufferBlock decoration; from SPIR-V 1.3 they get
     * their own StorageBuffer class. Both are treated as storage buffers,
     * because the distinction is a version artifact rather than a difference
     * in what has to be bound.
     */
    private static Kind kindOf(int storageClass) {
        return switch (storageClass) {
            case STORAGE_CLASS_STORAGE_BUFFER, STORAGE_CLASS_UNIFORM -> Kind.STORAGE_BUFFER;
            default -> Kind.OTHER;
        };
    }

    /** Read a null-terminated UTF-8 string packed into words. */
    private static String readString(int[] words, int from, int end) {
        StringBuilder text = new StringBuilder();
        for (int i = from; i < end; i++) {
            int word = words[i];
            for (int shift = 0; shift < 32; shift += 8) {
                int character = (word >>> shift) & 0xFF;
                if (character == 0) {
                    return text.toString();
                }
                text.append((char) character);
            }
        }
        return text.toString();
    }
}
