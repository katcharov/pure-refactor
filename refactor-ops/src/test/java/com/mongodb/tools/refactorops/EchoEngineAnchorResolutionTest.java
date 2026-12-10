package com.mongodb.tools.refactorops;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EchoEngineAnchorResolutionTest {

    static final String GREETER = "public class Greeter {\n"
            + "\n"
            + "    public String oldName() {\n"
            + "        return \"hi\";\n"
            + "    }\n"
            + "\n"
            + "    public String other(int a, String b) {\n"
            + "        return oldName();\n"
            + "    }\n"
            + "}\n";

    @Test
    void resolvesClassAndMethods(@TempDir final Path dir) throws Exception {
        GitTestRepo repo = new GitTestRepo(dir);
        repo.write("Greeter.java", GREETER);
        EchoEngine engine = new EchoEngine();
        Path file = repo.root.resolve("Greeter.java");
        assertArrayEquals(new int[] {1, 1, 10, 1}, engine.resolveAnchor("Greeter", file));
        assertArrayEquals(new int[] {3, 1, 5, 5}, engine.resolveAnchor("Greeter#oldName()", file));
        assertArrayEquals(new int[] {7, 1, 9, 5}, engine.resolveAnchor("Greeter#other(int,String)", file));
        assertThrows(AnchorMismatchException.class, () -> engine.resolveAnchor("Greeter#other(int)", file));
        assertThrows(AnchorMismatchException.class, () -> engine.resolveAnchor("Nope#oldName()", file));
    }
}
