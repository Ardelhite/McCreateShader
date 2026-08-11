package com.novacraftshader.platform;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.Platform;
import org.lwjgl.system.libffi.FFICIF;
import org.lwjgl.system.libffi.FFIType;
import org.lwjgl.system.libffi.LibFFI;
import org.lwjgl.system.macosx.MacOSXLibrary;
import org.lwjgl.system.macosx.ObjCRuntime;

import java.nio.ByteBuffer;

/**
 * The few Objective-C calls the Metal work needs, done from Java.
 *
 * <p>The Metal plan assumed a JNI + Objective-C++ bridge from the start. What
 * the present demo showed is that presentation needs so little of Objective-C
 * that LWJGL's bundled {@code objc_msgSend} binding covers it -- if the calls
 * are made correctly, which is exactly what this class exists to get right in
 * one place:
 *
 * <ul>
 *   <li>Classes come from their framework's own symbol table, not
 *       {@code objc_getClass}, which returns an unrealised handle in a process
 *       that never linked the framework.</li>
 *   <li>Objects come from {@code alloc}/{@code init}, never from autoreleasing
 *       conveniences: a JVM thread has no autorelease pool, so an autoreleased
 *       return is dead by the next message.</li>
 *   <li>Struct arguments ({@code CGRect}) go through libffi, because LWJGL's
 *       fixed msgSend signatures stop at scalars. The arm64 ABI passes the
 *       four doubles in registers, and libffi knows that; hand-rolling it as
 *       four scalar longs would not.</li>
 * </ul>
 */
public final class MacObjC {

    private static final long OBJC_MSG_SEND;

    static {
        OBJC_MSG_SEND = Platform.get() == Platform.MACOSX
                ? ObjCRuntime.getLibrary().getFunctionAddress("objc_msgSend")
                : 0;
    }

    private MacObjC() {}

    /** A selector. Cheap; the runtime interns them. */
    public static long sel(String name) {
        return ObjCRuntime.sel_getUid(name);
    }

    /**
     * A class, resolved from the framework that defines it.
     *
     * @param frameworkIdentifier e.g. {@code com.apple.QuartzCore}
     * @param className           e.g. {@code CAMetalLayer}
     * @return the class, or 0 when the framework or class is missing
     */
    public static long classIn(String frameworkIdentifier, String className) {
        try {
            return MacOSXLibrary.getWithIdentifier(frameworkIdentifier)
                    .getFunctionAddress("OBJC_CLASS_$_" + className);
        } catch (Throwable t) {
            return 0;
        }
    }

    /** {@code [receiver selector]}, returning an object or scalar. */
    public static long send(long receiver, long selector) {
        return JNI.invokePPP(receiver, selector, OBJC_MSG_SEND);
    }

    /** {@code [receiver selector:argument]} with one pointer-sized argument. */
    public static void send(long receiver, long selector, long argument) {
        JNI.invokePPPV(receiver, selector, argument, OBJC_MSG_SEND);
    }

    /** {@code [[cls alloc] init]}; the caller owns the result. */
    public static long allocInit(long cls) {
        long instance = send(cls, sel("alloc"));
        return instance == 0 ? 0 : send(instance, sel("init"));
    }

    /**
     * {@code [receiver selector:(CGRect){x, y, width, height}]}.
     *
     * <p>Through libffi: the struct is an HFA of four doubles on arm64 and
     * LWJGL's fixed msgSend signatures cannot express that.
     */
    public static void sendRect(long receiver, long selector,
                                double x, double y, double width, double height) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // CGRect described to libffi: a struct of four doubles.
            PointerBuffer elements = stack.mallocPointer(5);
            elements.put(LibFFI.ffi_type_double)
                    .put(LibFFI.ffi_type_double)
                    .put(LibFFI.ffi_type_double)
                    .put(LibFFI.ffi_type_double)
                    .put(MemoryUtil.NULL)
                    .flip();
            FFIType rectType = FFIType.calloc(stack)
                    .type(LibFFI.FFI_TYPE_STRUCT)
                    .elements(elements);

            PointerBuffer argumentTypes = stack.mallocPointer(3);
            argumentTypes.put(LibFFI.ffi_type_pointer)
                    .put(LibFFI.ffi_type_pointer)
                    .put(rectType)
                    .flip();

            FFICIF cif = FFICIF.calloc(stack);
            int status = LibFFI.ffi_prep_cif(cif, LibFFI.FFI_DEFAULT_ABI,
                    FFIType.create(LibFFI.ffi_type_void.address()), argumentTypes);
            if (status != LibFFI.FFI_OK) {
                throw new IllegalStateException("ffi_prep_cif failed: " + status);
            }

            ByteBuffer receiverValue = stack.malloc(8);
            receiverValue.putLong(0, receiver);
            ByteBuffer selectorValue = stack.malloc(8);
            selectorValue.putLong(0, selector);
            ByteBuffer rectValue = stack.malloc(32);
            rectValue.putDouble(0, x).putDouble(8, y)
                    .putDouble(16, width).putDouble(24, height);

            PointerBuffer argumentValues = stack.mallocPointer(3);
            argumentValues.put(MemoryUtil.memAddress(receiverValue))
                    .put(MemoryUtil.memAddress(selectorValue))
                    .put(MemoryUtil.memAddress(rectValue))
                    .flip();

            LibFFI.ffi_call(cif, OBJC_MSG_SEND, null, argumentValues);
        }
    }

    /** {@code [receiver selector:(CGSize){width, height}]}, via libffi. */
    public static void sendSize(long receiver, long selector,
                                double width, double height) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer elements = stack.mallocPointer(3);
            elements.put(LibFFI.ffi_type_double)
                    .put(LibFFI.ffi_type_double)
                    .put(MemoryUtil.NULL)
                    .flip();
            FFIType sizeType = FFIType.calloc(stack)
                    .type(LibFFI.FFI_TYPE_STRUCT)
                    .elements(elements);

            PointerBuffer argumentTypes = stack.mallocPointer(3);
            argumentTypes.put(LibFFI.ffi_type_pointer)
                    .put(LibFFI.ffi_type_pointer)
                    .put(sizeType)
                    .flip();

            FFICIF cif = FFICIF.calloc(stack);
            int status = LibFFI.ffi_prep_cif(cif, LibFFI.FFI_DEFAULT_ABI,
                    FFIType.create(LibFFI.ffi_type_void.address()), argumentTypes);
            if (status != LibFFI.FFI_OK) {
                throw new IllegalStateException("ffi_prep_cif failed: " + status);
            }

            ByteBuffer receiverValue = stack.malloc(8);
            receiverValue.putLong(0, receiver);
            ByteBuffer selectorValue = stack.malloc(8);
            selectorValue.putLong(0, selector);
            ByteBuffer sizeValue = stack.malloc(16);
            sizeValue.putDouble(0, width).putDouble(8, height);

            PointerBuffer argumentValues = stack.mallocPointer(3);
            argumentValues.put(MemoryUtil.memAddress(receiverValue))
                    .put(MemoryUtil.memAddress(selectorValue))
                    .put(MemoryUtil.memAddress(sizeValue))
                    .flip();

            LibFFI.ffi_call(cif, OBJC_MSG_SEND, null, argumentValues);
        }
    }

    /** {@code [receiver selector:(double)value]}, via libffi (CGFloat arg). */
    public static void sendDouble(long receiver, long selector, double value) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer argumentTypes = stack.mallocPointer(3);
            argumentTypes.put(LibFFI.ffi_type_pointer)
                    .put(LibFFI.ffi_type_pointer)
                    .put(LibFFI.ffi_type_double)
                    .flip();

            FFICIF cif = FFICIF.calloc(stack);
            int status = LibFFI.ffi_prep_cif(cif, LibFFI.FFI_DEFAULT_ABI,
                    FFIType.create(LibFFI.ffi_type_void.address()), argumentTypes);
            if (status != LibFFI.FFI_OK) {
                throw new IllegalStateException("ffi_prep_cif failed: " + status);
            }

            ByteBuffer receiverValue = stack.malloc(8);
            receiverValue.putLong(0, receiver);
            ByteBuffer selectorValue = stack.malloc(8);
            selectorValue.putLong(0, selector);
            ByteBuffer doubleValue = stack.malloc(8);
            doubleValue.putDouble(0, value);

            PointerBuffer argumentValues = stack.mallocPointer(3);
            argumentValues.put(MemoryUtil.memAddress(receiverValue))
                    .put(MemoryUtil.memAddress(selectorValue))
                    .put(MemoryUtil.memAddress(doubleValue))
                    .flip();

            LibFFI.ffi_call(cif, OBJC_MSG_SEND, null, argumentValues);
        }
    }
}
