package cn.edu.idle.ai;

/** Contains a fixed reason code only, never a provider body, Authorization header or key. */
public class ModelFailure extends RuntimeException {
    public ModelFailure(String reason) { super(reason); }
}
