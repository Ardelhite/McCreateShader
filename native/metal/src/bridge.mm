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
