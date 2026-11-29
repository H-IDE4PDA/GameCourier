package java.lang.invoke;
/** Compile-time stub only: android.jar lacks it; D8 desugars lambdas so it is never loaded. */
public final class LambdaMetafactory {
    public static final int FLAG_SERIALIZABLE = 1, FLAG_MARKERS = 2, FLAG_BRIDGES = 4;
    public static CallSite metafactory(MethodHandles.Lookup caller, String name, MethodType type, MethodType sam, MethodHandle impl, MethodType inst) throws LambdaConversionException { throw new UnsupportedOperationException(); }
    public static CallSite altMetafactory(MethodHandles.Lookup caller, String name, MethodType type, Object... args) throws LambdaConversionException { throw new UnsupportedOperationException(); }
}
