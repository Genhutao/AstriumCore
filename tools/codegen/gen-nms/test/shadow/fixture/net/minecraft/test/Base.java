package net.minecraft.test;

/**
 * Class-file index fixture for the shadow-memory end-to-end test.
 *
 * <p>This is a <b>plain</b> Java class (not a generated shadow class).  It is compiled and
 * jarred so the generator's {@code --classfile-index} path can recover the static flags and
 * inheritance that a Tiny v2 mapping file does not carry.  The generated shadow class for
 * {@code net.minecraft.test.Base} is what the test under {@code java/} exercises.</p>
 */
public class Base {
    private int baseInt;

    public int getBaseInt() {
        return baseInt;
    }

    public void setBaseInt(int value) {
        baseInt = value;
    }
}
