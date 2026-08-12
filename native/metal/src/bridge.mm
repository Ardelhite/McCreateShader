// The JNI + Objective-C++ bridge to Metal.
//
// Ownership rule (unified plan §7 lesson 8 territory): every object returned
// to Java is retained here and released only by an explicit nRelease call on
// the render thread. Nothing autoreleased crosses the JNI boundary -- a JVM
// thread has no autorelease pool.

#import <Metal/Metal.h>
#import <Foundation/Foundation.h>
#include <jni.h>
#include <atomic>

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_novacraftshader_metal_MetalBridge_nCreateDevice(JNIEnv *, jclass) {
    id<MTLDevice> device = MTLCreateSystemDefaultDevice();
    return (jlong)(__bridge_retained void *)device;
}

JNIEXPORT jstring JNICALL
Java_com_novacraftshader_metal_MetalBridge_nDeviceName(JNIEnv *env, jclass,
                                                       jlong handle) {
    id<MTLDevice> device = (__bridge id<MTLDevice>)(void *)handle;
    return env->NewStringUTF(device.name.UTF8String);
}

JNIEXPORT jlong JNICALL
Java_com_novacraftshader_metal_MetalBridge_nCreateCommandQueue(JNIEnv *, jclass,
                                                               jlong handle) {
    id<MTLDevice> device = (__bridge id<MTLDevice>)(void *)handle;
    id<MTLCommandQueue> queue = [device newCommandQueue];
    return (jlong)(__bridge_retained void *)queue;
}

// Submit one empty command buffer and wait for it: the smallest possible
// proof that encoding and submission work end to end.
JNIEXPORT jboolean JNICALL
Java_com_novacraftshader_metal_MetalBridge_nProbeSubmit(JNIEnv *, jclass,
                                                        jlong queueHandle) {
    @autoreleasepool {
        id<MTLCommandQueue> queue =
                (__bridge id<MTLCommandQueue>)(void *)queueHandle;
        id<MTLCommandBuffer> buffer = [queue commandBuffer];
        if (buffer == nil) {
            return JNI_FALSE;
        }
        [buffer commit];
        [buffer waitUntilCompleted];
        return buffer.status == MTLCommandBufferStatusCompleted
                ? JNI_TRUE : JNI_FALSE;
    }
}

JNIEXPORT jboolean JNICALL
Java_com_novacraftshader_metal_MetalBridge_nSupportsFamilyApple7(JNIEnv *, jclass,
                                                                jlong handle) {
    id<MTLDevice> device = (__bridge id<MTLDevice>)(void *)handle;
    return [device supportsFamily:MTLGPUFamilyApple7] ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_novacraftshader_metal_MetalBridge_nRelease(JNIEnv *, jclass,
                                                    jlong handle) {
    if (handle != 0) {
        CFRelease((void *)handle);
    }
}

}

// ---- The first replayed pass: the sky ----
//
// The Java side keeps computing the screen-space sky grid exactly as it does
// for the Vulkan backend; this end encodes it with a Metal pipeline whose MSL
// mirrors the Vulkan shader pair. One flip: the grid is generated in Vulkan's
// clip convention (y down), and Metal's NDC points up, so the vertex function
// negates y.

#import <QuartzCore/CAMetalLayer.h>

static NSString *const kSkyShader = @"#include <metal_stdlib>\n"
        "using namespace metal;\n"
        "struct VOut { float4 pos [[position]]; float4 color; };\n"
        "vertex VOut sky_vertex(uint vid [[vertex_id]],\n"
        "                       const device float *verts [[buffer(0)]]) {\n"
        "    uint base = vid * 6;\n"
        "    VOut out;\n"
        "    out.pos = float4(verts[base], -verts[base + 1], verts[base + 2], 1.0);\n"
        "    out.color = float4(verts[base + 3], verts[base + 4], verts[base + 5], 1.0);\n"
        "    return out;\n"
        "}\n"
        "fragment float4 sky_fragment(VOut in [[stage_in]]) {\n"
        "    return in.color;\n"
        "}\n";

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_novacraftshader_metal_MetalBridge_nCreateSkyPipeline(JNIEnv *, jclass,
                                                              jlong deviceHandle) {
    @autoreleasepool {
        id<MTLDevice> device = (__bridge id<MTLDevice>)(void *)deviceHandle;
        NSError *error = nil;
        id<MTLLibrary> library = [device newLibraryWithSource:kSkyShader
                                                      options:nil
                                                        error:&error];
        if (library == nil) {
            NSLog(@"novacraftmetal: sky shader failed: %@", error);
            return 0;
        }
        MTLRenderPipelineDescriptor *descriptor =
                [[MTLRenderPipelineDescriptor alloc] init];
        descriptor.vertexFunction = [library newFunctionWithName:@"sky_vertex"];
        descriptor.fragmentFunction = [library newFunctionWithName:@"sky_fragment"];
        descriptor.colorAttachments[0].pixelFormat = MTLPixelFormatBGRA8Unorm;
        descriptor.depthAttachmentPixelFormat = MTLPixelFormatDepth32Float;
        id<MTLRenderPipelineState> state =
                [device newRenderPipelineStateWithDescriptor:descriptor error:&error];
        if (state == nil) {
            NSLog(@"novacraftmetal: sky pipeline failed: %@", error);
            return 0;
        }
        return (jlong)(__bridge_retained void *)state;
    }
}

JNIEXPORT jlong JNICALL
Java_com_novacraftshader_metal_MetalBridge_nCreateSharedBuffer(JNIEnv *, jclass,
                                                               jlong deviceHandle,
                                                               jlong bytes) {
    id<MTLDevice> device = (__bridge id<MTLDevice>)(void *)deviceHandle;
    id<MTLBuffer> buffer = [device newBufferWithLength:(NSUInteger)bytes
                                               options:MTLResourceStorageModeShared];
    return (jlong)(__bridge_retained void *)buffer;
}

JNIEXPORT jlong JNICALL
Java_com_novacraftshader_metal_MetalBridge_nBufferContents(JNIEnv *, jclass,
                                                           jlong bufferHandle) {
    id<MTLBuffer> buffer = (__bridge id<MTLBuffer>)(void *)bufferHandle;
    return (jlong)buffer.contents;
}

// One frame: clear, draw the sky grid, present. Returns false when the layer
// had no drawable this instant -- a normal pause, never an error.
JNIEXPORT jboolean JNICALL
Java_com_novacraftshader_metal_MetalBridge_nEncodeSkyFrame(JNIEnv *, jclass,
                                                           jlong queueHandle,
                                                           jlong layerHandle,
                                                           jlong pipelineHandle,
                                                           jlong bufferHandle,
                                                           jint vertexCount) {
    @autoreleasepool {
        id<MTLCommandQueue> queue =
                (__bridge id<MTLCommandQueue>)(void *)queueHandle;
        CAMetalLayer *layer = (__bridge CAMetalLayer *)(void *)layerHandle;
        id<MTLRenderPipelineState> pipeline =
                (__bridge id<MTLRenderPipelineState>)(void *)pipelineHandle;
        id<MTLBuffer> vertices = (__bridge id<MTLBuffer>)(void *)bufferHandle;

        id<CAMetalDrawable> drawable = [layer nextDrawable];
        if (drawable == nil) {
            return JNI_FALSE;
        }
        MTLRenderPassDescriptor *pass = [MTLRenderPassDescriptor renderPassDescriptor];
        pass.colorAttachments[0].texture = drawable.texture;
        pass.colorAttachments[0].loadAction = MTLLoadActionClear;
        pass.colorAttachments[0].clearColor = MTLClearColorMake(0, 0, 0, 1);
        pass.colorAttachments[0].storeAction = MTLStoreActionStore;

        id<MTLCommandBuffer> commands = [queue commandBuffer];
        id<MTLRenderCommandEncoder> encoder =
                [commands renderCommandEncoderWithDescriptor:pass];
        [encoder setRenderPipelineState:pipeline];
        [encoder setVertexBuffer:vertices offset:0 atIndex:0];
        [encoder drawPrimitives:MTLPrimitiveTypeTriangle
                    vertexStart:0
                    vertexCount:(NSUInteger)vertexCount];
        [encoder endEncoding];
        [commands presentDrawable:drawable];
        [commands commit];
        return JNI_TRUE;
    }
}

}

// ---- Frame-scoped encoding for multi-pass replay ----
//
// The single-shot sky entry point cannot compose with terrain, so a frame
// context owns the drawable, command buffer and one render encoder for the
// whole frame: begin (clear colour + depth) -> sky -> terrain batches ->
// end (present). Everything in the context is retained on begin and released
// on end.

struct NCFrameContext {
    void *commandBuffer;   // id<MTLCommandBuffer>, retained
    void *encoder;         // id<MTLRenderCommandEncoder>, retained (after nBeginRenderPass)
    void *drawable;        // id<CAMetalDrawable>, retained
};

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_novacraftshader_metal_MetalBridge_nCreateDepthTexture(JNIEnv *, jclass,
                                                               jlong deviceHandle,
                                                               jint width,
                                                               jint height) {
    id<MTLDevice> device = (__bridge id<MTLDevice>)(void *)deviceHandle;
    MTLTextureDescriptor *descriptor = [MTLTextureDescriptor
            texture2DDescriptorWithPixelFormat:MTLPixelFormatDepth32Float
                                         width:(NSUInteger)width
                                        height:(NSUInteger)height
                                     mipmapped:NO];
    // Memoryless on Apple GPUs (B4): the depth buffer lives and dies on the
    // tile -- loadAction is Clear, storeAction DontCare, and nothing samples
    // it -- so it never needs system memory at all (a 3840x2160 Depth32 is
    // 33 MB it no longer occupies).
    if ([device supportsFamily:MTLGPUFamilyApple1]) {
        descriptor.storageMode = MTLStorageModeMemoryless;
    } else {
        descriptor.storageMode = MTLStorageModePrivate;
    }
    descriptor.usage = MTLTextureUsageRenderTarget;
    id<MTLTexture> texture = [device newTextureWithDescriptor:descriptor];
    return (jlong)(__bridge_retained void *)texture;
}

JNIEXPORT jlong JNICALL
Java_com_novacraftshader_metal_MetalBridge_nCreateRgbaTexture(JNIEnv *, jclass,
                                                              jlong deviceHandle,
                                                              jint width,
                                                              jint height) {
    id<MTLDevice> device = (__bridge id<MTLDevice>)(void *)deviceHandle;
    MTLTextureDescriptor *descriptor = [MTLTextureDescriptor
            texture2DDescriptorWithPixelFormat:MTLPixelFormatRGBA8Unorm
                                         width:(NSUInteger)width
                                        height:(NSUInteger)height
                                     mipmapped:NO];
    descriptor.storageMode = MTLStorageModeShared;
    descriptor.usage = MTLTextureUsageShaderRead;
    id<MTLTexture> texture = [device newTextureWithDescriptor:descriptor];
    return (jlong)(__bridge_retained void *)texture;
}

JNIEXPORT jlong JNICALL
Java_com_novacraftshader_metal_MetalBridge_nCreateRgbaTextureMipmapped(JNIEnv *, jclass,
                                                                       jlong deviceHandle,
                                                                       jint width,
                                                                       jint height) {
    id<MTLDevice> device = (__bridge id<MTLDevice>)(void *)deviceHandle;
    MTLTextureDescriptor *descriptor = [MTLTextureDescriptor
            texture2DDescriptorWithPixelFormat:MTLPixelFormatRGBA8Unorm
                                         width:(NSUInteger)width
                                        height:(NSUInteger)height
                                     mipmapped:YES];
    descriptor.storageMode = MTLStorageModeShared;
    // RenderTarget so generateMipmaps' blit path is unambiguously legal.
    descriptor.usage = MTLTextureUsageShaderRead | MTLTextureUsageRenderTarget;
    id<MTLTexture> texture = [device newTextureWithDescriptor:descriptor];
    return (jlong)(__bridge_retained void *)texture;
}

JNIEXPORT void JNICALL
Java_com_novacraftshader_metal_MetalBridge_nTextureUploadRegion(JNIEnv *, jclass,
                                                                jlong textureHandle,
                                                                jint x, jint y,
                                                                jint width, jint height,
                                                                jlong dataAddress,
                                                                jlong sourceRowBytes) {
    id<MTLTexture> texture = (__bridge id<MTLTexture>)(void *)textureHandle;
    [texture replaceRegion:MTLRegionMake2D((NSUInteger)x, (NSUInteger)y,
                                           (NSUInteger)width, (NSUInteger)height)
               mipmapLevel:0
                 withBytes:(const void *)dataAddress
               bytesPerRow:(NSUInteger)sourceRowBytes];
}

// Regenerate a texture's mip chain on its own command buffer; fire and
// forget, ordering against frame command buffers comes from queue order.
JNIEXPORT void JNICALL
Java_com_novacraftshader_metal_MetalBridge_nGenerateMipmaps(JNIEnv *, jclass,
                                                            jlong queueHandle,
                                                            jlong textureHandle) {
    @autoreleasepool {
        id<MTLCommandQueue> queue =
                (__bridge id<MTLCommandQueue>)(void *)queueHandle;
        id<MTLCommandBuffer> commands = [queue commandBuffer];
        id<MTLBlitCommandEncoder> blit = [commands blitCommandEncoder];
        [blit generateMipmapsForTexture:
                (__bridge id<MTLTexture>)(void *)textureHandle];
        [blit endEncoding];
        [commands commit];
    }
}

JNIEXPORT void JNICALL
Java_com_novacraftshader_metal_MetalBridge_nTextureUpload(JNIEnv *, jclass,
                                                          jlong textureHandle,
                                                          jint width, jint height,
                                                          jlong dataAddress) {
    id<MTLTexture> texture = (__bridge id<MTLTexture>)(void *)textureHandle;
    [texture replaceRegion:MTLRegionMake2D(0, 0, (NSUInteger)width,
                                           (NSUInteger)height)
               mipmapLevel:0
                 withBytes:(const void *)dataAddress
               bytesPerRow:(NSUInteger)width * 4];
}

// Sodium's compact chunk vertex, decoded exactly as the Vulkan shader does.
// The lightmap is sampled in the vertex stage; fog is linear, sphere or
// cylinder shaped. Metal's NDC has y up (like GL) and z in [0,1], so the
// caller's matrices compress z only and never flip y.
static NSString *const kSodiumShader = @"#include <metal_stdlib>\n"
        "using namespace metal;\n"
        "struct SodiumVertex {\n"
        "    packed_uint2 position;\n"
        "    uchar4 color;\n"
        "    packed_ushort2 tex;\n"
        "    uchar4 light;\n"
        "};\n"
        "struct PushData {\n"
        "    float4x4 mvp;\n"
        "    float4 regionOffset;\n"
        "    float4 fogColor;\n"
        "    float4 fogParams;\n"
        "};\n"
        "struct VOut {\n"
        "    float4 pos [[position]];\n"
        "    float4 color;\n"
        "    float2 uv;\n"
        "    float fog;\n"
        "};\n"
        "vertex VOut chunk_vertex(uint vid [[vertex_id]],\n"
        "        const device SodiumVertex *verts [[buffer(0)]],\n"
        "        constant PushData &push [[buffer(1)]],\n"
        "        texture2d<float> lightmap [[texture(1)]]) {\n"
        "    SodiumVertex v = verts[vid];\n"
        "    uint2 word = uint2(v.position);\n"
        "    uint3 hi = (uint3(word.x) >> uint3(0, 10, 20)) & 0x3FFu;\n"
        "    uint3 lo = (uint3(word.y) >> uint3(0, 10, 20)) & 0x3FFu;\n"
        "    float3 local = float3((hi << 10) | lo) * (32.0 / 1048576.0) - 8.0;\n"
        "    uint drawId = v.light.w;\n"
        "    float3 section = float3((uint3(drawId) >> uint3(5, 0, 2))\n"
        "            & uint3(7, 3, 7)) * 16.0;\n"
        "    float3 position = local + section + push.regionOffset.xyz;\n"
        "    VOut out;\n"
        "    out.pos = push.mvp * float4(position, 1.0);\n"
        "    constexpr sampler lightSampler(filter::linear,\n"
        "            address::clamp_to_edge);\n"
        "    float2 lightCoord = float2(uint2(v.light.xy)) / 256.0;\n"
        "    float3 light = lightmap.sample(lightSampler, lightCoord).rgb;\n"
        "    out.color = float4(float3(v.color.rgb) / 255.0 * light,\n"
        "            float(v.color.a) / 255.0);\n"
        "    out.uv = float2(uint2(v.tex) & 0x7FFFu) / 32768.0;\n"
        "    float dist = push.fogParams.z > 0.5\n"
        "            ? max(length(position.xz), abs(position.y))\n"
        "            : length(position);\n"
        "    out.fog = clamp((push.fogParams.y - dist)\n"
        "            / (push.fogParams.y - push.fogParams.x), 0.0, 1.0);\n"
        "    return out;\n"
        "}\n"
        "fragment float4 chunk_fragment(VOut in [[stage_in]],\n"
        "        constant PushData &push [[buffer(1)]],\n"
        "        texture2d<float> atlas [[texture(0)]]) {\n"
        "    constexpr sampler atlasSampler(filter::nearest,\n"
        "            mip_filter::linear, address::repeat);\n"
        "    float4 texel = atlas.sample(atlasSampler, in.uv);\n"
        "    if (texel.a < 0.1) {\n"
        "        discard_fragment();\n"
        "    }\n"
        "    float4 color = texel * in.color;\n"
        "    return float4(mix(push.fogColor.rgb, color.rgb, in.fog), color.a);\n"
        "}\n";

JNIEXPORT jlong JNICALL
Java_com_novacraftshader_metal_MetalBridge_nCreateSodiumPipeline(JNIEnv *, jclass,
                                                                jlong deviceHandle,
                                                                jboolean translucent) {
    @autoreleasepool {
        id<MTLDevice> device = (__bridge id<MTLDevice>)(void *)deviceHandle;
        NSError *error = nil;
        id<MTLLibrary> library = [device newLibraryWithSource:kSodiumShader
                                                      options:nil
                                                        error:&error];
        if (library == nil) {
            NSLog(@"novacraftmetal: sodium shader failed: %@", error);
            return 0;
        }
        MTLRenderPipelineDescriptor *descriptor =
                [[MTLRenderPipelineDescriptor alloc] init];
        descriptor.vertexFunction = [library newFunctionWithName:@"chunk_vertex"];
        descriptor.fragmentFunction = [library newFunctionWithName:@"chunk_fragment"];
        descriptor.colorAttachments[0].pixelFormat = MTLPixelFormatBGRA8Unorm;
        descriptor.depthAttachmentPixelFormat = MTLPixelFormatDepth32Float;
        if (translucent) {
            descriptor.colorAttachments[0].blendingEnabled = YES;
            descriptor.colorAttachments[0].sourceRGBBlendFactor =
                    MTLBlendFactorSourceAlpha;
            descriptor.colorAttachments[0].destinationRGBBlendFactor =
                    MTLBlendFactorOneMinusSourceAlpha;
            descriptor.colorAttachments[0].sourceAlphaBlendFactor =
                    MTLBlendFactorOne;
            descriptor.colorAttachments[0].destinationAlphaBlendFactor =
                    MTLBlendFactorOneMinusSourceAlpha;
        }
        id<MTLRenderPipelineState> state =
                [device newRenderPipelineStateWithDescriptor:descriptor error:&error];
        if (state == nil) {
            NSLog(@"novacraftmetal: sodium pipeline failed: %@", error);
            return 0;
        }
        return (jlong)(__bridge_retained void *)state;
    }
}

// Vanilla's BLOCK vertex, byte for byte (stride 32: pos@0 f32x3, color@12
// u8x4, uv@16 f32x2, light@24 u16x2; the normal at 28 is not consumed). The
// push data, fog and lightmap sampling match the Sodium shader exactly, so a
// vanilla section draws through the same encode path with a one-draw batch.
static NSString *const kVanillaTerrainShader = @"#include <metal_stdlib>\n"
        "using namespace metal;\n"
        "struct BlockVertex {\n"
        "    packed_float3 position;\n"
        "    uchar4 color;\n"
        "    packed_float2 uv;\n"
        "    packed_ushort2 light;\n"
        "};\n"
        "struct PushData {\n"
        "    float4x4 mvp;\n"
        "    float4 sectionOffset;\n"
        "    float4 fogColor;\n"
        "    float4 fogParams;\n"
        "};\n"
        "struct VOut {\n"
        "    float4 pos [[position]];\n"
        "    float4 color;\n"
        "    float2 uv;\n"
        "    float fog;\n"
        "};\n"
        "vertex VOut block_vertex(uint vid [[vertex_id]],\n"
        "        device const uchar *raw [[buffer(0)]],\n"
        "        constant PushData &push [[buffer(1)]],\n"
        "        texture2d<float> lightmap [[texture(1)]]) {\n"
        "    device const BlockVertex *v = (device const BlockVertex *)(raw + vid * 32);\n"
        "    float3 position = float3(v->position);\n"
        "    VOut out;\n"
        "    out.pos = push.mvp * float4(position, 1.0);\n"
        "    constexpr sampler ls(filter::linear, address::clamp_to_edge);\n"
        "    float2 lc = clamp(float2(uint2(ushort2(v->light))) / 256.0,\n"
        "            0.03125, 0.96875);\n"
        "    float3 light = lightmap.sample(ls, lc).rgb;\n"
        "    out.color = float4(float3(v->color.rgb) / 255.0 * light,\n"
        "            float(v->color.a) / 255.0);\n"
        "    out.uv = float2(v->uv);\n"
        "    float3 rel = position + push.sectionOffset.xyz;\n"
        "    float dist = push.fogParams.z > 0.5\n"
        "            ? max(length(rel.xz), abs(rel.y))\n"
        "            : length(rel);\n"
        "    out.fog = clamp((push.fogParams.y - dist)\n"
        "            / (push.fogParams.y - push.fogParams.x), 0.0, 1.0);\n"
        "    return out;\n"
        "}\n"
        "fragment float4 block_fragment(VOut in [[stage_in]],\n"
        "        constant PushData &push [[buffer(1)]],\n"
        "        texture2d<float> atlas [[texture(0)]]) {\n"
        "    constexpr sampler atlasSampler(filter::nearest,\n"
        "            mip_filter::linear, address::repeat);\n"
        "    float4 texel = atlas.sample(atlasSampler, in.uv);\n"
        "    if (texel.a < 0.1) {\n"
        "        discard_fragment();\n"
        "    }\n"
        "    float4 color = texel * in.color;\n"
        "    return float4(mix(push.fogColor.rgb, color.rgb, in.fog), color.a);\n"
        "}\n";

JNIEXPORT jlong JNICALL
Java_com_novacraftshader_metal_MetalBridge_nCreateTerrainPipeline(JNIEnv *, jclass,
                                                                  jlong deviceHandle,
                                                                  jboolean translucent) {
    @autoreleasepool {
        id<MTLDevice> device = (__bridge id<MTLDevice>)(void *)deviceHandle;
        NSError *error = nil;
        id<MTLLibrary> library = [device newLibraryWithSource:kVanillaTerrainShader
                                                      options:nil
                                                        error:&error];
        if (library == nil) {
            NSLog(@"novacraftmetal: vanilla terrain shader failed: %@", error);
            return 0;
        }
        MTLRenderPipelineDescriptor *descriptor =
                [[MTLRenderPipelineDescriptor alloc] init];
        descriptor.vertexFunction = [library newFunctionWithName:@"block_vertex"];
        descriptor.fragmentFunction = [library newFunctionWithName:@"block_fragment"];
        descriptor.colorAttachments[0].pixelFormat = MTLPixelFormatBGRA8Unorm;
        descriptor.depthAttachmentPixelFormat = MTLPixelFormatDepth32Float;
        if (translucent) {
            descriptor.colorAttachments[0].blendingEnabled = YES;
            descriptor.colorAttachments[0].sourceRGBBlendFactor =
                    MTLBlendFactorSourceAlpha;
            descriptor.colorAttachments[0].destinationRGBBlendFactor =
                    MTLBlendFactorOneMinusSourceAlpha;
            descriptor.colorAttachments[0].sourceAlphaBlendFactor =
                    MTLBlendFactorOne;
            descriptor.colorAttachments[0].destinationAlphaBlendFactor =
                    MTLBlendFactorOneMinusSourceAlpha;
        }
        id<MTLRenderPipelineState> state =
                [device newRenderPipelineStateWithDescriptor:descriptor error:&error];
        if (state == nil) {
            NSLog(@"novacraftmetal: vanilla terrain pipeline failed: %@", error);
            return 0;
        }
        return (jlong)(__bridge_retained void *)state;
    }
}

JNIEXPORT jlong JNICALL
Java_com_novacraftshader_metal_MetalBridge_nCreateDepthState(JNIEnv *, jclass,
                                                             jlong deviceHandle,
                                                             jboolean writeDepth,
                                                             jboolean testDepth) {
    id<MTLDevice> device = (__bridge id<MTLDevice>)(void *)deviceHandle;
    MTLDepthStencilDescriptor *descriptor = [[MTLDepthStencilDescriptor alloc] init];
    // Screen-space GUI ignores depth entirely: draw order is the stacking
    // rule, exactly as in the Vulkan pipelines.
    descriptor.depthCompareFunction = testDepth == JNI_TRUE
            ? MTLCompareFunctionLess : MTLCompareFunctionAlways;
    descriptor.depthWriteEnabled = writeDepth == JNI_TRUE;
    id<MTLDepthStencilState> state =
            [device newDepthStencilStateWithDescriptor:descriptor];
    return (jlong)(__bridge_retained void *)state;
}

// Acquire the drawable and open the command buffer. The render encoder is
// NOT created yet: GPU culling (a blit reset + compute dispatch) has to be
// recorded before the render pass, in this same command buffer.
JNIEXPORT jlong JNICALL
Java_com_novacraftshader_metal_MetalBridge_nBeginFrame(JNIEnv *, jclass,
                                                       jlong queueHandle,
                                                       jlong layerHandle) {
    @autoreleasepool {
        id<MTLCommandQueue> queue =
                (__bridge id<MTLCommandQueue>)(void *)queueHandle;
        CAMetalLayer *layer = (__bridge CAMetalLayer *)(void *)layerHandle;
        id<CAMetalDrawable> drawable = [layer nextDrawable];
        if (drawable == nil) {
            return 0;
        }
        id<MTLCommandBuffer> commands = [queue commandBuffer];
        NCFrameContext *context = new NCFrameContext();
        context->commandBuffer = (__bridge_retained void *)commands;
        context->encoder = nullptr;
        context->drawable = (__bridge_retained void *)drawable;
        return (jlong)context;
    }
}

// Open the frame's single render pass (colour + depth clear).
JNIEXPORT void JNICALL
Java_com_novacraftshader_metal_MetalBridge_nBeginRenderPass(JNIEnv *, jclass,
                                                            jlong contextHandle,
                                                            jlong depthTextureHandle) {
    NCFrameContext *context = (NCFrameContext *)contextHandle;
    @autoreleasepool {
        id<MTLCommandBuffer> commands =
                (__bridge id<MTLCommandBuffer>)context->commandBuffer;
        id<CAMetalDrawable> drawable =
                (__bridge id<CAMetalDrawable>)context->drawable;
        MTLRenderPassDescriptor *pass = [MTLRenderPassDescriptor renderPassDescriptor];
        pass.colorAttachments[0].texture = drawable.texture;
        pass.colorAttachments[0].loadAction = MTLLoadActionClear;
        pass.colorAttachments[0].clearColor = MTLClearColorMake(0, 0, 0, 1);
        pass.colorAttachments[0].storeAction = MTLStoreActionStore;
        if (depthTextureHandle != 0) {
            pass.depthAttachment.texture =
                    (__bridge id<MTLTexture>)(void *)depthTextureHandle;
            pass.depthAttachment.loadAction = MTLLoadActionClear;
            pass.depthAttachment.clearDepth = 1.0;
            pass.depthAttachment.storeAction = MTLStoreActionDontCare;
        }
        id<MTLRenderCommandEncoder> encoder =
                [commands renderCommandEncoderWithDescriptor:pass];
        context->encoder = (__bridge_retained void *)encoder;
    }
}

JNIEXPORT void JNICALL
Java_com_novacraftshader_metal_MetalBridge_nEncodeSkyPass(JNIEnv *, jclass,
                                                          jlong contextHandle,
                                                          jlong pipelineHandle,
                                                          jlong depthStateHandle,
                                                          jlong bufferHandle,
                                                          jint vertexCount) {
    NCFrameContext *context = (NCFrameContext *)contextHandle;
    id<MTLRenderCommandEncoder> encoder =
            (__bridge id<MTLRenderCommandEncoder>)context->encoder;
    [encoder setRenderPipelineState:
            (__bridge id<MTLRenderPipelineState>)(void *)pipelineHandle];
    [encoder setDepthStencilState:
            (__bridge id<MTLDepthStencilState>)(void *)depthStateHandle];
    [encoder setVertexBuffer:(__bridge id<MTLBuffer>)(void *)bufferHandle
                      offset:0
                     atIndex:0];
    [encoder drawPrimitives:MTLPrimitiveTypeTriangle
                vertexStart:0
                vertexCount:(NSUInteger)vertexCount];
}

// One Sodium region batch: constants once, then the multi-draw expansion.
JNIEXPORT void JNICALL
Java_com_novacraftshader_metal_MetalBridge_nEncodeSodiumBatch(JNIEnv *env, jclass,
                                                              jlong contextHandle,
                                                              jlong pipelineHandle,
                                                              jlong depthStateHandle,
                                                              jlong vertexBufferHandle,
                                                              jlong indexBufferHandle,
                                                              jlong atlasHandle,
                                                              jlong lightmapHandle,
                                                              jlong constantsAddress,
                                                              jint constantsBytes,
                                                              jintArray indexCounts,
                                                              jintArray firstIndices,
                                                              jintArray baseVertices) {
    NCFrameContext *context = (NCFrameContext *)contextHandle;
    id<MTLRenderCommandEncoder> encoder =
            (__bridge id<MTLRenderCommandEncoder>)context->encoder;
    [encoder setRenderPipelineState:
            (__bridge id<MTLRenderPipelineState>)(void *)pipelineHandle];
    [encoder setDepthStencilState:
            (__bridge id<MTLDepthStencilState>)(void *)depthStateHandle];
    [encoder setCullMode:MTLCullModeBack];
    [encoder setFrontFacingWinding:MTLWindingCounterClockwise];
    [encoder setVertexBuffer:(__bridge id<MTLBuffer>)(void *)vertexBufferHandle
                      offset:0
                     atIndex:0];
    [encoder setVertexBytes:(const void *)constantsAddress
                     length:(NSUInteger)constantsBytes
                    atIndex:1];
    [encoder setFragmentBytes:(const void *)constantsAddress
                       length:(NSUInteger)constantsBytes
                      atIndex:1];
    [encoder setVertexTexture:(__bridge id<MTLTexture>)(void *)lightmapHandle
                      atIndex:1];
    [encoder setFragmentTexture:(__bridge id<MTLTexture>)(void *)atlasHandle
                        atIndex:0];

    jsize drawCount = env->GetArrayLength(indexCounts);
    jint *counts = env->GetIntArrayElements(indexCounts, nullptr);
    jint *firsts = env->GetIntArrayElements(firstIndices, nullptr);
    jint *bases = env->GetIntArrayElements(baseVertices, nullptr);
    id<MTLBuffer> indices = (__bridge id<MTLBuffer>)(void *)indexBufferHandle;
    for (jsize i = 0; i < drawCount; i++) {
        [encoder drawIndexedPrimitives:MTLPrimitiveTypeTriangle
                            indexCount:(NSUInteger)counts[i]
                             indexType:MTLIndexTypeUInt32
                           indexBuffer:indices
                     indexBufferOffset:(NSUInteger)firsts[i] * 4
                         instanceCount:1
                            baseVertex:(NSInteger)bases[i]
                          baseInstance:0];
    }
    env->ReleaseIntArrayElements(indexCounts, counts, JNI_ABORT);
    env->ReleaseIntArrayElements(firstIndices, firsts, JNI_ABORT);
    env->ReleaseIntArrayElements(baseVertices, bases, JNI_ABORT);
}

// ---- Immediate-mode replay (entities, particles, text, GUI) ----
//
// Six vertex layouts share three fragment shadings, mirroring EntityPipeline
// exactly: position/colour/UV/lightmap mean the same thing everywhere, only
// the byte offsets differ, so each layout gets a small fetch function reading
// the arena as raw bytes. The texture sampler is an encoder-set state (not a
// constexpr) because wrap is per-texture, carried over from GL.

static NSString *const kImmediateShader = @"#include <metal_stdlib>\n"
        "using namespace metal;\n"
        "struct PushData { float4x4 mvp; float4 tint; };\n"
        "struct VOut { float4 pos [[position]]; float4 color; float2 uv;\n"
        "             float4 overlay; };\n"
        "static inline float3 sampleLight(texture2d<float> lightmap, ushort2 raw) {\n"
        "    constexpr sampler ls(filter::linear, address::clamp_to_edge);\n"
        "    float2 lc = clamp(float2(uint2(raw)) / 256.0, 0.03125, 0.96875);\n"
        "    return lightmap.sample(ls, lc).rgb;\n"
        "}\n"
        // NEW_ENTITY, 36 bytes: pos@0 color@12 uv@16 overlay@24 light@28.
        // The overlay (hurt flash) is sampled per vertex like vanilla does.
        "vertex VOut imm_entity(uint vid [[vertex_id]],\n"
        "        device const uchar *verts [[buffer(0)]],\n"
        "        constant PushData &push [[buffer(1)]],\n"
        "        texture2d<float> lightmap [[texture(1)]],\n"
        "        texture2d<float> overlay [[texture(2)]]) {\n"
        "    device const uchar *v = verts + vid * 36;\n"
        "    float3 pos = float3(*(device const packed_float3 *)v);\n"
        "    float4 color = float4(*(device const uchar4 *)(v + 12)) / 255.0;\n"
        "    float2 uv = float2(*(device const packed_float2 *)(v + 16));\n"
        "    ushort2 ov = ushort2(*(device const packed_ushort2 *)(v + 24));\n"
        "    ushort2 raw = ushort2(*(device const packed_ushort2 *)(v + 28));\n"
        "    VOut out;\n"
        "    out.pos = push.mvp * float4(pos, 1.0);\n"
        "    out.color = float4(color.rgb * sampleLight(lightmap, raw), color.a)\n"
        "            * push.tint;\n"
        "    out.uv = uv;\n"
        "    constexpr sampler os(filter::nearest, address::clamp_to_edge);\n"
        "    out.overlay = overlay.sample(os,\n"
        "            (float2(uint2(ov)) + 0.5) / 16.0);\n"
        "    return out;\n"
        "}\n"
        // PARTICLE, 28 bytes: pos@0 uv@12 color@20 light@24.
        "vertex VOut imm_particle(uint vid [[vertex_id]],\n"
        "        device const uchar *verts [[buffer(0)]],\n"
        "        constant PushData &push [[buffer(1)]],\n"
        "        texture2d<float> lightmap [[texture(1)]]) {\n"
        "    device const uchar *v = verts + vid * 28;\n"
        "    float3 pos = float3(*(device const packed_float3 *)v);\n"
        "    float2 uv = float2(*(device const packed_float2 *)(v + 12));\n"
        "    float4 color = float4(*(device const uchar4 *)(v + 20)) / 255.0;\n"
        "    ushort2 raw = ushort2(*(device const packed_ushort2 *)(v + 24));\n"
        "    VOut out;\n"
        "    out.pos = push.mvp * float4(pos, 1.0);\n"
        "    out.color = float4(color.rgb * sampleLight(lightmap, raw), color.a)\n"
        "            * push.tint;\n"
        "    out.uv = uv;\n"
        "    out.overlay = float4(0.0, 0.0, 0.0, 1.0);\n"
        "    return out;\n"
        "}\n"
        // POSITION_COLOR_TEX_LIGHTMAP (text), 28 bytes: pos@0 color@12 uv@16 light@24.
        "vertex VOut imm_text(uint vid [[vertex_id]],\n"
        "        device const uchar *verts [[buffer(0)]],\n"
        "        constant PushData &push [[buffer(1)]],\n"
        "        texture2d<float> lightmap [[texture(1)]]) {\n"
        "    device const uchar *v = verts + vid * 28;\n"
        "    float3 pos = float3(*(device const packed_float3 *)v);\n"
        "    float4 color = float4(*(device const uchar4 *)(v + 12)) / 255.0;\n"
        "    float2 uv = float2(*(device const packed_float2 *)(v + 16));\n"
        "    ushort2 raw = ushort2(*(device const packed_ushort2 *)(v + 24));\n"
        "    VOut out;\n"
        "    out.pos = push.mvp * float4(pos, 1.0);\n"
        "    out.color = float4(color.rgb * sampleLight(lightmap, raw), color.a)\n"
        "            * push.tint;\n"
        "    out.uv = uv;\n"
        "    out.overlay = float4(0.0, 0.0, 0.0, 1.0);\n"
        "    return out;\n"
        "}\n"
        // POSITION_TEX_COLOR, 24 bytes: pos@0 uv@12 color@20. No lightmap.
        "vertex VOut imm_gui_tex(uint vid [[vertex_id]],\n"
        "        device const uchar *verts [[buffer(0)]],\n"
        "        constant PushData &push [[buffer(1)]]) {\n"
        "    device const uchar *v = verts + vid * 24;\n"
        "    float3 pos = float3(*(device const packed_float3 *)v);\n"
        "    float2 uv = float2(*(device const packed_float2 *)(v + 12));\n"
        "    float4 color = float4(*(device const uchar4 *)(v + 20)) / 255.0;\n"
        "    VOut out;\n"
        "    out.pos = push.mvp * float4(pos, 1.0);\n"
        "    out.color = color * push.tint;\n"
        "    out.uv = uv;\n"
        "    out.overlay = float4(0.0, 0.0, 0.0, 1.0);\n"
        "    return out;\n"
        "}\n"
        // POSITION_COLOR, 16 bytes: pos@0 color@12. Flat fills.
        "vertex VOut imm_gui_color(uint vid [[vertex_id]],\n"
        "        device const uchar *verts [[buffer(0)]],\n"
        "        constant PushData &push [[buffer(1)]]) {\n"
        "    device const uchar *v = verts + vid * 16;\n"
        "    float3 pos = float3(*(device const packed_float3 *)v);\n"
        "    float4 color = float4(*(device const uchar4 *)(v + 12)) / 255.0;\n"
        "    VOut out;\n"
        "    out.pos = push.mvp * float4(pos, 1.0);\n"
        "    out.color = color * push.tint;\n"
        "    out.uv = float2(0.0);\n"
        "    out.overlay = float4(0.0, 0.0, 0.0, 1.0);\n"
        "    return out;\n"
        "}\n"
        // POSITION_TEX, 20 bytes: pos@0 uv@12. The tint is the whole colour.
        "vertex VOut imm_gui_blit(uint vid [[vertex_id]],\n"
        "        device const uchar *verts [[buffer(0)]],\n"
        "        constant PushData &push [[buffer(1)]]) {\n"
        "    device const uchar *v = verts + vid * 20;\n"
        "    float3 pos = float3(*(device const packed_float3 *)v);\n"
        "    float2 uv = float2(*(device const packed_float2 *)(v + 12));\n"
        "    VOut out;\n"
        "    out.pos = push.mvp * float4(pos, 1.0);\n"
        "    out.color = push.tint;\n"
        "    out.uv = uv;\n"
        "    out.overlay = float4(0.0, 0.0, 0.0, 1.0);\n"
        "    return out;\n"
        "}\n"
        "fragment float4 imm_frag_entity(VOut in [[stage_in]],\n"
        "        texture2d<float> tex [[texture(0)]],\n"
        "        sampler texSampler [[sampler(0)]]) {\n"
        "    float4 texel = tex.sample(texSampler, in.uv);\n"
        "    if (texel.a < 0.1) {\n"
        "        discard_fragment();\n"
        "    }\n"
        "    float4 color = texel * in.color;\n"
        "    return float4(mix(in.overlay.rgb, color.rgb, in.overlay.a),\n"
        "            color.a);\n"
        "}\n"
        "fragment float4 imm_frag_tex(VOut in [[stage_in]],\n"
        "        texture2d<float> tex [[texture(0)]],\n"
        "        sampler texSampler [[sampler(0)]]) {\n"
        "    float4 texel = tex.sample(texSampler, in.uv);\n"
        "    if (texel.a < 0.1) {\n"
        "        discard_fragment();\n"
        "    }\n"
        "    return texel * in.color;\n"
        "}\n"
        "fragment float4 imm_frag_plain(VOut in [[stage_in]]) {\n"
        "    return in.color;\n"
        "}\n";

// Kind ordinals follow EntityPipeline.Kind: 0 ENTITY, 1 ENTITY_TRANSLUCENT,
// 2 PARTICLE, 3 TEXT, 4 GUI_TEX, 5 GUI_COLOR, 6 GUI_BLIT,
// 7 GUI_BLIT_MULTIPLY, 8 GUI_BLIT_INVERT.
JNIEXPORT jlong JNICALL
Java_com_novacraftshader_metal_MetalBridge_nCreateImmediatePipeline(JNIEnv *, jclass,
                                                                    jlong deviceHandle,
                                                                    jint kind) {
    @autoreleasepool {
        id<MTLDevice> device = (__bridge id<MTLDevice>)(void *)deviceHandle;
        NSError *error = nil;
        id<MTLLibrary> library = [device newLibraryWithSource:kImmediateShader
                                                      options:nil
                                                        error:&error];
        if (library == nil) {
            NSLog(@"novacraftmetal: immediate shader failed: %@", error);
            return 0;
        }
        NSString *vertexName;
        switch (kind) {
            case 0: case 1: vertexName = @"imm_entity"; break;
            case 2: vertexName = @"imm_particle"; break;
            case 3: case 9: vertexName = @"imm_text"; break;
            case 4: vertexName = @"imm_gui_tex"; break;
            case 5: vertexName = @"imm_gui_color"; break;
            default: vertexName = @"imm_gui_blit"; break;
        }
        MTLRenderPipelineDescriptor *descriptor =
                [[MTLRenderPipelineDescriptor alloc] init];
        descriptor.vertexFunction = [library newFunctionWithName:vertexName];
        NSString *fragmentName = kind == 5 ? @"imm_frag_plain"
                : (kind <= 1 ? @"imm_frag_entity" : @"imm_frag_tex");
        descriptor.fragmentFunction = [library newFunctionWithName:fragmentName];
        descriptor.colorAttachments[0].pixelFormat = MTLPixelFormatBGRA8Unorm;
        descriptor.depthAttachmentPixelFormat = MTLPixelFormatDepth32Float;
        if (kind != 0) {
            descriptor.colorAttachments[0].blendingEnabled = YES;
            if (kind == 7) {
                // GL's vignette blend: dst * (1 - src).
                descriptor.colorAttachments[0].sourceRGBBlendFactor =
                        MTLBlendFactorZero;
                descriptor.colorAttachments[0].destinationRGBBlendFactor =
                        MTLBlendFactorOneMinusSourceColor;
                descriptor.colorAttachments[0].sourceAlphaBlendFactor =
                        MTLBlendFactorZero;
                descriptor.colorAttachments[0].destinationAlphaBlendFactor =
                        MTLBlendFactorOne;
            } else if (kind == 8) {
                // GL's crosshair blend: invert against the destination.
                descriptor.colorAttachments[0].sourceRGBBlendFactor =
                        MTLBlendFactorOneMinusDestinationColor;
                descriptor.colorAttachments[0].destinationRGBBlendFactor =
                        MTLBlendFactorOneMinusSourceColor;
                descriptor.colorAttachments[0].sourceAlphaBlendFactor =
                        MTLBlendFactorOne;
                descriptor.colorAttachments[0].destinationAlphaBlendFactor =
                        MTLBlendFactorZero;
            } else {
                descriptor.colorAttachments[0].sourceRGBBlendFactor =
                        MTLBlendFactorSourceAlpha;
                descriptor.colorAttachments[0].destinationRGBBlendFactor =
                        MTLBlendFactorOneMinusSourceAlpha;
                descriptor.colorAttachments[0].sourceAlphaBlendFactor =
                        MTLBlendFactorOne;
                descriptor.colorAttachments[0].destinationAlphaBlendFactor =
                        MTLBlendFactorOneMinusSourceAlpha;
            }
        }
        id<MTLRenderPipelineState> state =
                [device newRenderPipelineStateWithDescriptor:descriptor error:&error];
        if (state == nil) {
            NSLog(@"novacraftmetal: immediate pipeline %d failed: %@", kind, error);
            return 0;
        }
        return (jlong)(__bridge_retained void *)state;
    }
}

JNIEXPORT jlong JNICALL
Java_com_novacraftshader_metal_MetalBridge_nCreateSamplerState(JNIEnv *, jclass,
                                                               jlong deviceHandle,
                                                               jboolean clamp) {
    id<MTLDevice> device = (__bridge id<MTLDevice>)(void *)deviceHandle;
    MTLSamplerDescriptor *descriptor = [[MTLSamplerDescriptor alloc] init];
    descriptor.minFilter = MTLSamplerMinMagFilterNearest;
    descriptor.magFilter = MTLSamplerMinMagFilterNearest;
    // REPEAT is GL's default and rain depends on it; clamped textures (the
    // entity shadow) get the clamped twin. Unified plan §7 lesson 4.
    MTLSamplerAddressMode mode = clamp == JNI_TRUE
            ? MTLSamplerAddressModeClampToEdge : MTLSamplerAddressModeRepeat;
    descriptor.sAddressMode = mode;
    descriptor.tAddressMode = mode;
    id<MTLSamplerState> state = [device newSamplerStateWithDescriptor:descriptor];
    return (jlong)(__bridge_retained void *)state;
}

// One immediate mesh: vertex bytes at an arena offset, quad indices from 0.
JNIEXPORT void JNICALL
Java_com_novacraftshader_metal_MetalBridge_nEncodeImmediateDraw(JNIEnv *, jclass,
                                                                jlong contextHandle,
                                                                jlong pipelineHandle,
                                                                jlong depthStateHandle,
                                                                jlong vertexBufferHandle,
                                                                jlong vertexOffset,
                                                                jlong indexBufferHandle,
                                                                jint indexCount,
                                                                jlong textureHandle,
                                                                jlong lightmapHandle,
                                                                jlong overlayHandle,
                                                                jlong samplerHandle,
                                                                jlong constantsAddress,
                                                                jint constantsBytes) {
    NCFrameContext *context = (NCFrameContext *)contextHandle;
    id<MTLRenderCommandEncoder> encoder =
            (__bridge id<MTLRenderCommandEncoder>)context->encoder;
    [encoder setRenderPipelineState:
            (__bridge id<MTLRenderPipelineState>)(void *)pipelineHandle];
    [encoder setDepthStencilState:
            (__bridge id<MTLDepthStencilState>)(void *)depthStateHandle];
    // GL draws these with culling off, and the terrain encode before this
    // leaves cull-back set on the shared encoder.
    [encoder setCullMode:MTLCullModeNone];
    [encoder setVertexBuffer:(__bridge id<MTLBuffer>)(void *)vertexBufferHandle
                      offset:(NSUInteger)vertexOffset
                     atIndex:0];
    [encoder setVertexBytes:(const void *)constantsAddress
                     length:(NSUInteger)constantsBytes
                    atIndex:1];
    if (lightmapHandle != 0) {
        [encoder setVertexTexture:(__bridge id<MTLTexture>)(void *)lightmapHandle
                          atIndex:1];
    }
    if (overlayHandle != 0) {
        [encoder setVertexTexture:(__bridge id<MTLTexture>)(void *)overlayHandle
                          atIndex:2];
    }
    if (textureHandle != 0) {
        [encoder setFragmentTexture:(__bridge id<MTLTexture>)(void *)textureHandle
                            atIndex:0];
    }
    if (samplerHandle != 0) {
        [encoder setFragmentSamplerState:
                (__bridge id<MTLSamplerState>)(void *)samplerHandle
                                 atIndex:0];
    }
    [encoder drawIndexedPrimitives:MTLPrimitiveTypeTriangle
                        indexCount:(NSUInteger)indexCount
                         indexType:MTLIndexTypeUInt32
                       indexBuffer:(__bridge id<MTLBuffer>)(void *)indexBufferHandle
                 indexBufferOffset:0];
}

static std::atomic<double> gLastGpuMs{0.0};

JNIEXPORT void JNICALL
Java_com_novacraftshader_metal_MetalBridge_nEndFrame(JNIEnv *, jclass,
                                                     jlong contextHandle) {
    NCFrameContext *context = (NCFrameContext *)contextHandle;
    @autoreleasepool {
        id<MTLRenderCommandEncoder> encoder =
                (__bridge_transfer id<MTLRenderCommandEncoder>)context->encoder;
        id<MTLCommandBuffer> commands =
                (__bridge_transfer id<MTLCommandBuffer>)context->commandBuffer;
        id<CAMetalDrawable> drawable =
                (__bridge_transfer id<CAMetalDrawable>)context->drawable;
        [encoder endEncoding];
        [commands presentDrawable:drawable];
        [commands addCompletedHandler:^(id<MTLCommandBuffer> completed) {
            gLastGpuMs.store((completed.GPUEndTime - completed.GPUStartTime)
                    * 1000.0);
        }];
        [commands commit];
    }
    delete context;
}

JNIEXPORT jdouble JNICALL
Java_com_novacraftshader_metal_MetalBridge_nLastGpuMs(JNIEnv *, jclass) {
    return gLastGpuMs.load();
}

}

// ---- GPU frustum culling + indirect draw (B4) ----
//
// One compute dispatch culls every recorded vanilla section against the
// frustum and, for the survivors, writes the draw straight into an indirect
// command buffer; the render pass then replays the whole phase with a single
// executeCommandsInBuffer. Metal 3 bindless carries the per-draw resources:
// buffer GPU addresses and texture resource IDs written by the CPU into the
// draw-ref and constants blocks, declared as real pointer/texture fields in
// MSL. Culled slots simply stay unencoded -- a blit reset each frame makes
// them no-ops.

static NSString *const kCullShader = @"#include <metal_stdlib>\n"
        "using namespace metal;\n"
        "struct DrawRef {\n"
        "    device const void *vertexBuffer;\n"   // gpuAddress, written by CPU
        "    device const void *constants;\n"
        "    float4 aabbMin;\n"
        "    float4 aabbMax;\n"
        "    uint indexCount;\n"
        "    uint pad0; uint pad1; uint pad2;\n"
        "};\n"
        "struct CullParams {\n"
        "    float4 planes[6];\n"
        "    device const uint *quadIndices;\n"
        "    command_buffer icb;\n"          // bindless: gpuResourceID from CPU
        "    uint count;\n"
        "    uint pad;\n"
        "};\n"
        "kernel void cull_encode(uint tid [[thread_position_in_grid]],\n"
        "        device const DrawRef *draws [[buffer(0)]],\n"
        "        constant CullParams &params [[buffer(1)]]) {\n"
        "    if (tid >= params.count) {\n"
        "        return;\n"
        "    }\n"
        "    DrawRef d = draws[tid];\n"
        "    for (uint p = 0; p < 6; p++) {\n"
        "        float4 pl = params.planes[p];\n"
        "        float3 v = float3(pl.x > 0.0 ? d.aabbMax.x : d.aabbMin.x,\n"
        "                          pl.y > 0.0 ? d.aabbMax.y : d.aabbMin.y,\n"
        "                          pl.z > 0.0 ? d.aabbMax.z : d.aabbMin.z);\n"
        "        if (dot(pl.xyz, v) + pl.w < 0.0) {\n"
        "            return;\n"
        "        }\n"
        "    }\n"
        "    render_command cmd(params.icb, tid);\n"
        "    cmd.set_vertex_buffer(d.vertexBuffer, 0);\n"
        "    cmd.set_vertex_buffer(d.constants, 1);\n"
        "    cmd.set_fragment_buffer(d.constants, 1);\n"
        "    cmd.draw_indexed_primitives(primitive_type::triangle,\n"
        "            d.indexCount, params.quadIndices, 1, 0, 0);\n"
        "}\n";

// The vanilla BLOCK shaders again, with the textures moved into the push
// block as bindless fields: indirect draws do not see encoder texture
// bindings, so the constants carry everything.
static NSString *const kVanillaIcbShader = @"#include <metal_stdlib>\n"
        "using namespace metal;\n"
        "struct BlockVertex {\n"
        "    packed_float3 position;\n"
        "    uchar4 color;\n"
        "    packed_float2 uv;\n"
        "    packed_ushort2 light;\n"
        "};\n"
        "struct PushData {\n"
        "    float4x4 mvp;\n"
        "    float4 sectionOffset;\n"
        "    float4 fogColor;\n"
        "    float4 fogParams;\n"
        "    texture2d<float> atlas;\n"
        "    texture2d<float> lightmap;\n"
        "};\n"
        "struct VOut {\n"
        "    float4 pos [[position]];\n"
        "    float4 color;\n"
        "    float2 uv;\n"
        "    float fog;\n"
        "};\n"
        "vertex VOut block_vertex_icb(uint vid [[vertex_id]],\n"
        "        device const uchar *raw [[buffer(0)]],\n"
        "        constant PushData &push [[buffer(1)]]) {\n"
        "    device const BlockVertex *v = (device const BlockVertex *)(raw + vid * 32);\n"
        "    float3 position = float3(v->position);\n"
        "    VOut out;\n"
        "    out.pos = push.mvp * float4(position, 1.0);\n"
        "    constexpr sampler ls(filter::linear, address::clamp_to_edge);\n"
        "    float2 lc = clamp(float2(uint2(ushort2(v->light))) / 256.0,\n"
        "            0.03125, 0.96875);\n"
        "    float3 light = push.lightmap.sample(ls, lc).rgb;\n"
        "    out.color = float4(float3(v->color.rgb) / 255.0 * light,\n"
        "            float(v->color.a) / 255.0);\n"
        "    out.uv = float2(v->uv);\n"
        "    float3 rel = position + push.sectionOffset.xyz;\n"
        "    float dist = push.fogParams.z > 0.5\n"
        "            ? max(length(rel.xz), abs(rel.y))\n"
        "            : length(rel);\n"
        "    out.fog = clamp((push.fogParams.y - dist)\n"
        "            / (push.fogParams.y - push.fogParams.x), 0.0, 1.0);\n"
        "    return out;\n"
        "}\n"
        "fragment float4 block_fragment_icb(VOut in [[stage_in]],\n"
        "        constant PushData &push [[buffer(1)]]) {\n"
        "    constexpr sampler atlasSampler(filter::nearest,\n"
        "            mip_filter::linear, address::repeat);\n"
        "    float4 texel = push.atlas.sample(atlasSampler, in.uv);\n"
        "    if (texel.a < 0.1) {\n"
        "        discard_fragment();\n"
        "    }\n"
        "    float4 color = texel * in.color;\n"
        "    return float4(mix(push.fogColor.rgb, color.rgb, in.fog), color.a);\n"
        "}\n";

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_novacraftshader_metal_MetalBridge_nCreateCullPipeline(JNIEnv *, jclass,
                                                               jlong deviceHandle) {
    @autoreleasepool {
        id<MTLDevice> device = (__bridge id<MTLDevice>)(void *)deviceHandle;
        NSError *error = nil;
        id<MTLLibrary> library = [device newLibraryWithSource:kCullShader
                                                      options:nil
                                                        error:&error];
        if (library == nil) {
            NSLog(@"novacraftmetal: cull shader failed: %@", error);
            return 0;
        }
        id<MTLComputePipelineState> state = [device
                newComputePipelineStateWithFunction:
                        [library newFunctionWithName:@"cull_encode"]
                                              error:&error];
        if (state == nil) {
            NSLog(@"novacraftmetal: cull pipeline failed: %@", error);
            return 0;
        }
        return (jlong)(__bridge_retained void *)state;
    }
}

JNIEXPORT jlong JNICALL
Java_com_novacraftshader_metal_MetalBridge_nCreateIcbTerrainPipeline(JNIEnv *, jclass,
                                                                     jlong deviceHandle,
                                                                     jboolean translucent) {
    @autoreleasepool {
        id<MTLDevice> device = (__bridge id<MTLDevice>)(void *)deviceHandle;
        NSError *error = nil;
        id<MTLLibrary> library = [device newLibraryWithSource:kVanillaIcbShader
                                                      options:nil
                                                        error:&error];
        if (library == nil) {
            NSLog(@"novacraftmetal: icb terrain shader failed: %@", error);
            return 0;
        }
        MTLRenderPipelineDescriptor *descriptor =
                [[MTLRenderPipelineDescriptor alloc] init];
        descriptor.vertexFunction = [library newFunctionWithName:@"block_vertex_icb"];
        descriptor.fragmentFunction = [library newFunctionWithName:@"block_fragment_icb"];
        descriptor.colorAttachments[0].pixelFormat = MTLPixelFormatBGRA8Unorm;
        descriptor.depthAttachmentPixelFormat = MTLPixelFormatDepth32Float;
        descriptor.supportIndirectCommandBuffers = YES;
        if (translucent) {
            descriptor.colorAttachments[0].blendingEnabled = YES;
            descriptor.colorAttachments[0].sourceRGBBlendFactor =
                    MTLBlendFactorSourceAlpha;
            descriptor.colorAttachments[0].destinationRGBBlendFactor =
                    MTLBlendFactorOneMinusSourceAlpha;
            descriptor.colorAttachments[0].sourceAlphaBlendFactor =
                    MTLBlendFactorOne;
            descriptor.colorAttachments[0].destinationAlphaBlendFactor =
                    MTLBlendFactorOneMinusSourceAlpha;
        }
        id<MTLRenderPipelineState> state =
                [device newRenderPipelineStateWithDescriptor:descriptor error:&error];
        if (state == nil) {
            NSLog(@"novacraftmetal: icb terrain pipeline failed: %@", error);
            return 0;
        }
        return (jlong)(__bridge_retained void *)state;
    }
}

JNIEXPORT jlong JNICALL
Java_com_novacraftshader_metal_MetalBridge_nCreateIcb(JNIEnv *, jclass,
                                                      jlong deviceHandle,
                                                      jint maxCommands) {
    @autoreleasepool {
        id<MTLDevice> device = (__bridge id<MTLDevice>)(void *)deviceHandle;
        MTLIndirectCommandBufferDescriptor *descriptor =
                [[MTLIndirectCommandBufferDescriptor alloc] init];
        descriptor.commandTypes = MTLIndirectCommandTypeDrawIndexed;
        descriptor.inheritPipelineState = YES;
        descriptor.inheritBuffers = NO;
        descriptor.maxVertexBufferBindCount = 2;
        descriptor.maxFragmentBufferBindCount = 2;
        id<MTLIndirectCommandBuffer> icb = [device
                newIndirectCommandBufferWithDescriptor:descriptor
                                       maxCommandCount:(NSUInteger)maxCommands
                                               options:0];
        return (jlong)(__bridge_retained void *)icb;
    }
}

JNIEXPORT jlong JNICALL
Java_com_novacraftshader_metal_MetalBridge_nBufferGpuAddress(JNIEnv *, jclass,
                                                             jlong bufferHandle) {
    id<MTLBuffer> buffer = (__bridge id<MTLBuffer>)(void *)bufferHandle;
    return (jlong)buffer.gpuAddress;
}

JNIEXPORT jlong JNICALL
Java_com_novacraftshader_metal_MetalBridge_nTextureGpuId(JNIEnv *, jclass,
                                                         jlong textureHandle) {
    id<MTLTexture> texture = (__bridge id<MTLTexture>)(void *)textureHandle;
    MTLResourceID rid = texture.gpuResourceID;
    return (jlong)rid._impl;
}

JNIEXPORT jlong JNICALL
Java_com_novacraftshader_metal_MetalBridge_nIcbGpuId(JNIEnv *, jclass,
                                                     jlong icbHandle) {
    id<MTLIndirectCommandBuffer> icb =
            (__bridge id<MTLIndirectCommandBuffer>)(void *)icbHandle;
    MTLResourceID rid = icb.gpuResourceID;
    return (jlong)rid._impl;
}

// Reset the used ICB range, then cull-and-encode it in one dispatch. Runs
// before nBeginRenderPass on the frame's command buffer.
JNIEXPORT void JNICALL
Java_com_novacraftshader_metal_MetalBridge_nDispatchCull(JNIEnv *, jclass,
                                                         jlong contextHandle,
                                                         jlong cullPipelineHandle,
                                                         jlong icbHandle,
                                                         jlong drawRefsBufferHandle,
                                                         jlong paramsAddress,
                                                         jint paramsBytes,
                                                         jint count) {
    NCFrameContext *context = (NCFrameContext *)contextHandle;
    @autoreleasepool {
        id<MTLCommandBuffer> commands =
                (__bridge id<MTLCommandBuffer>)context->commandBuffer;
        id<MTLIndirectCommandBuffer> icb =
                (__bridge id<MTLIndirectCommandBuffer>)(void *)icbHandle;
        id<MTLBlitCommandEncoder> blit = [commands blitCommandEncoder];
        [blit resetCommandsInBuffer:icb withRange:NSMakeRange(0, (NSUInteger)count)];
        [blit endEncoding];

        id<MTLComputeCommandEncoder> compute = [commands computeCommandEncoder];
        id<MTLComputePipelineState> pipeline =
                (__bridge id<MTLComputePipelineState>)(void *)cullPipelineHandle;
        [compute setComputePipelineState:pipeline];
        [compute setBuffer:(__bridge id<MTLBuffer>)(void *)drawRefsBufferHandle
                    offset:0
                   atIndex:0];
        [compute setBytes:(const void *)paramsAddress
                   length:(NSUInteger)paramsBytes
                  atIndex:1];
        // The ICB reaches the kernel bindlessly (its gpuResourceID sits in
        // the params block), so residency is declared here explicitly.
        [compute useResource:icb usage:MTLResourceUsageWrite];
        NSUInteger width = pipeline.threadExecutionWidth;
        [compute dispatchThreads:MTLSizeMake((NSUInteger)count, 1, 1)
           threadsPerThreadgroup:MTLSizeMake(width, 1, 1)];
        [compute endEncoding];
    }
}

// Execute a culled phase: one call replays every surviving section.
JNIEXPORT void JNICALL
Java_com_novacraftshader_metal_MetalBridge_nExecuteIcb(JNIEnv *env, jclass,
                                                       jlong contextHandle,
                                                       jlong pipelineHandle,
                                                       jlong depthStateHandle,
                                                       jlong icbHandle,
                                                       jint base,
                                                       jint count,
                                                       jlongArray residencyBuffers,
                                                       jlongArray residencyTextures) {
    if (count <= 0) {
        return;
    }
    NCFrameContext *context = (NCFrameContext *)contextHandle;
    @autoreleasepool {
        id<MTLRenderCommandEncoder> encoder =
                (__bridge id<MTLRenderCommandEncoder>)context->encoder;
        [encoder setRenderPipelineState:
                (__bridge id<MTLRenderPipelineState>)(void *)pipelineHandle];
        [encoder setDepthStencilState:
                (__bridge id<MTLDepthStencilState>)(void *)depthStateHandle];
        [encoder setCullMode:MTLCullModeBack];
        [encoder setFrontFacingWinding:MTLWindingCounterClockwise];

        jsize bufferCount = env->GetArrayLength(residencyBuffers);
        jlong *buffers = env->GetLongArrayElements(residencyBuffers, nullptr);
        for (jsize i = 0; i < bufferCount; i++) {
            [encoder useResource:(__bridge id<MTLBuffer>)(void *)buffers[i]
                           usage:MTLResourceUsageRead
                          stages:MTLRenderStageVertex | MTLRenderStageFragment];
        }
        env->ReleaseLongArrayElements(residencyBuffers, buffers, JNI_ABORT);
        jsize textureCount = env->GetArrayLength(residencyTextures);
        jlong *textures = env->GetLongArrayElements(residencyTextures, nullptr);
        for (jsize i = 0; i < textureCount; i++) {
            [encoder useResource:(__bridge id<MTLTexture>)(void *)textures[i]
                           usage:MTLResourceUsageRead
                          stages:MTLRenderStageVertex | MTLRenderStageFragment];
        }
        env->ReleaseLongArrayElements(residencyTextures, textures, JNI_ABORT);

        [encoder executeCommandsInBuffer:
                (__bridge id<MTLIndirectCommandBuffer>)(void *)icbHandle
                               withRange:NSMakeRange((NSUInteger)base,
                                                     (NSUInteger)count)];
    }
}

}
