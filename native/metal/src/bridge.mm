// The JNI + Objective-C++ bridge to Metal.
//
// Ownership rule (unified plan §7 lesson 8 territory): every object returned
// to Java is retained here and released only by an explicit nRelease call on
// the render thread. Nothing autoreleased crosses the JNI boundary -- a JVM
// thread has no autorelease pool.

#import <Metal/Metal.h>
#import <Foundation/Foundation.h>
#include <jni.h>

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
    void *encoder;         // id<MTLRenderCommandEncoder>, retained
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
    descriptor.storageMode = MTLStorageModePrivate;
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
        "    constexpr sampler atlasSampler(filter::nearest, address::repeat);\n"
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

JNIEXPORT jlong JNICALL
Java_com_novacraftshader_metal_MetalBridge_nCreateDepthState(JNIEnv *, jclass,
                                                             jlong deviceHandle,
                                                             jboolean writeDepth) {
    id<MTLDevice> device = (__bridge id<MTLDevice>)(void *)deviceHandle;
    MTLDepthStencilDescriptor *descriptor = [[MTLDepthStencilDescriptor alloc] init];
    descriptor.depthCompareFunction = MTLCompareFunctionLess;
    descriptor.depthWriteEnabled = writeDepth == JNI_TRUE;
    id<MTLDepthStencilState> state =
            [device newDepthStencilStateWithDescriptor:descriptor];
    return (jlong)(__bridge_retained void *)state;
}

JNIEXPORT jlong JNICALL
Java_com_novacraftshader_metal_MetalBridge_nBeginFrame(JNIEnv *, jclass,
                                                       jlong queueHandle,
                                                       jlong layerHandle,
                                                       jlong depthTextureHandle) {
    @autoreleasepool {
        id<MTLCommandQueue> queue =
                (__bridge id<MTLCommandQueue>)(void *)queueHandle;
        CAMetalLayer *layer = (__bridge CAMetalLayer *)(void *)layerHandle;
        id<CAMetalDrawable> drawable = [layer nextDrawable];
        if (drawable == nil) {
            return 0;
        }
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
        id<MTLCommandBuffer> commands = [queue commandBuffer];
        id<MTLRenderCommandEncoder> encoder =
                [commands renderCommandEncoderWithDescriptor:pass];

        NCFrameContext *context = new NCFrameContext();
        context->commandBuffer = (__bridge_retained void *)commands;
        context->encoder = (__bridge_retained void *)encoder;
        context->drawable = (__bridge_retained void *)drawable;
        return (jlong)context;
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
        [commands commit];
    }
    delete context;
}

}
