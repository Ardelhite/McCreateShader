# NovaCraftShader Compute API

GPU compute for NeoForge mods, on Windows, Linux and macOS.

Windows and Linux use native Vulkan; macOS goes through MoltenVK to Metal, with
MoltenVK supplied by LWJGL so nothing needs installing. Minecraft's own OpenGL
rendering is untouched.

A working example lives in [`src/sample`](../src/sample). It compiles against
the published API jar and nothing else, so it is also the proof that this
document is complete.

---

## Before anything else: compute is optional

Plenty of machines cannot provide it — no driver, an old driver, a headless
server, a virtual GPU. That is a normal outcome, not an error, so it is reported
as a value:

```java
ComputeSupport support = NovaCraftShaderCompute.support();
if (!support.isUsable()) {
    LOGGER.info("Compute unavailable: {}", support.detail());
    return;   // carry on without it
}
```

`support()` is cheap, safe to call at any time, and worth calling rather than
caching — before NovaCraftShader has finished starting up the answer is "not
yet". It carries the device name, type, Vulkan version and the two limits most
likely to constrain a design (`maxWorkgroupInvocations`, `maxStorageBufferBytes`).

**Never make your mod's ability to load depend on it.**

## Dependency

Compile against the API jar:

```gradle
dependencies {
    compileOnly 'com.novacraftshader:novacraftshader:0.1.0:api'
}
```

And declare the dependency as optional, ordered after:

```toml
[[dependencies.yourmod]]
    modId="novacraftshader"
    type="optional"
    versionRange="[0.1.0,)"
    ordering="AFTER"
    side="CLIENT"
```

`optional` because your mod should work without it. `AFTER` because otherwise
`support()` may run before NovaCraftShader has started and report "not ready".

## A complete example

```java
try (ComputeSession session = NovaCraftShaderCompute.open("yourmod")) {
    ComputeProgram program = session.compile(SHADER, "blur", 2, 8);

    try (ComputeBuffer in = session.createFloatBuffer(count);
         ComputeBuffer out = session.createFloatBuffer(count)) {

        in.write(values);

        ByteBuffer params = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder());
        params.putInt(0, count);
        params.putFloat(4, radius);

        session.dispatch(program, List.of(in, out), params,
                         program.workgroupsFor(count));

        out.read(results);
    }
}
```

## Sessions

A session is your handle on the GPU. It owns its own memory allocator and
command pool over the shared device, which means resources are attributable to
you, another mod closing its session cannot take your buffers with it, and a
leak is reported against whoever caused it.

Close it. `session.usage()` reports what it is holding, which is the first thing
to look at when memory grows:

```
Usage[owner=yourmod, buffers=2, programs=1, tasks=0,
      allocatedBytes=65536, peakBytes=131072, liveAllocations=2]
```

Sessions are **not thread-safe**. Use one per thread, or synchronize.

## Programs

`compile()` takes GLSL, the number of storage buffers, and the push constant
size. Those last two are checked against the compiled SPIR-V and a mismatch is
refused:

```
Shader 'blur' does not match its declared layout. Shader binds 2 storage
buffer(s) [set=0 binding=0, set=0 binding=1] but the pipeline declares 3.
```

This check exists because the alternative is silence. A descriptor that never
gets written reads as zeros, so a miscounted buffer produces a run that
completes successfully and returns the wrong answer. That cost a day of
debugging before the check existed.

Shaders must bind storage buffers at consecutive bindings from 0 in set 0.

`program.workgroupsFor(n)` reads `local_size_x` out of the compiled shader and
returns the workgroup count needed. Use it rather than repeating the number:

```glsl
layout(local_size_x = 64) in;
```

It rounds up, so the last workgroup runs past the end of your data. **Bound-check
in the shader:**

```glsl
if (i >= params.count) return;
```

## Buffers

Device-local, with staging handled underneath. Hand over float arrays or byte
buffers; memory types, staging buffers and cache flushes are not your problem.

Each `write()` and `read()` is its own submission, waited on before returning.
Simple and correct. Batching several transfers with a dispatch into one
submission is a later optimisation and not one to make before there is something
to measure.

## Working asynchronously

`dispatch()` blocks. From the render thread, don't:

```java
ComputeTask task = session.dispatchAsync(program, List.of(in, out), params, groups);

// ... get on with the frame ...

if (task.isComplete()) {
    out.read(results);
    task.close();
}
```

Or use a future:

```java
task.asFuture().thenRun(() -> { /* runs on the session's waiter thread */ });
```

Three rules:

1. **Do not read a buffer the task writes until it completes.** You will get
   whatever happened to be there.
2. **Close the task.** That is what releases the command buffer and fence, and
   it waits for the GPU first.
3. **Close tasks before the buffers they used.** A buffer still bound by an
   unfinished dispatch refuses to close, with an explanation. Destroying one the
   GPU is still reading corrupts memory rather than failing cleanly.

Up to 64 dispatches may be in flight per program.

## Errors

| Situation | What happens |
|---|---|
| No Vulkan on this machine | `support().isUsable()` is false. No exception. |
| Shader does not compile | `ComputeException` with the compiler's message |
| Declared layout disagrees with the shader | `ComputeException` naming both sides |
| Buffer larger than the device allows | `ComputeException` naming the limit |
| Wrong number of buffers bound, or push constants missing | `ComputeException` |
| Closing a buffer still bound by a running dispatch | `ComputeException` |
| GPU stops responding | The device is marked lost; every later call fails immediately with the reason. Restart to recover. |

`ComputeException` is unchecked. It signals a mistake or a failure once work is
under way — never "this machine has no GPU", which you can ask about first.

## Diagnostics

NovaCraftShader writes a capability report on startup:

```
<gameDir>/novacraftshader/runs/<run-id>/capabilities.json
```

It carries the GPU, driver, every extension, feature and limit, which device was
selected and why the others were not. Ask for it when a user reports that your
compute work misbehaves; it is what makes the failure reproducible.

## Shader portability

The compute path is validated on MoltenVK (macOS) and Mesa lavapipe (Linux), and
the same shader produces the same numbers on both within one or two units in the
last place. Bear in mind:

- **A GPU may fuse `a * b + c` into one operation**, rounding once where the CPU
  rounds twice. Compare with a tolerance, not for equality.
- **macOS has no Validation Layers.** They are hosted by the Vulkan loader and
  MoltenVK is loaded directly as an ICD. Test on Linux or Windows before
  trusting that your shader's Vulkan usage is correct.
- **MoltenVK withholds some features.** `capabilities.json` lists what the device
  reported under `portabilitySubset`; on Apple Silicon `samplerMipLodBias`,
  `pointPolygons` and the tessellation modes are absent.
