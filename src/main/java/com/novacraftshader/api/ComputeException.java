package com.novacraftshader.api;

/**
 * A compute operation could not be carried out.
 *
 * <p>Thrown for mistakes and for failures that occur once work is under way: a
 * shader that does not compile, a buffer larger than the device allows, a
 * device that stops responding.
 *
 * <p>Not thrown for "this machine has no Vulkan". That is an ordinary answer,
 * available from {@link NovaCraftShaderCompute#support()} before anything is
 * attempted, and a caller should never have to discover it by catching
 * something.
 */
public class ComputeException extends RuntimeException {

    public ComputeException(String message) {
        super(message);
    }

    public ComputeException(String message, Throwable cause) {
        super(message, cause);
    }
}
