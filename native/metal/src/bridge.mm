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
