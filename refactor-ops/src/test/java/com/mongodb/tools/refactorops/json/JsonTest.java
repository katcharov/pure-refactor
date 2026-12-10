package com.mongodb.tools.refactorops.json;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class JsonTest {

    @Test
    void parsesAndWritesCompactly() {
        Object value = Json.parse(" {\"a\": [1, 2.5, \"x\\n\\\"y\", true, null], \"b\": {}} ");
        assertEquals("{\"a\":[1,2.5,\"x\\n\\\"y\",true,null],\"b\":{}}", Json.write(value));
    }

    @Test
    void prettyPrintsOneElementPerLine() {
        Map<String, Object> op = new LinkedHashMap<>();
        op.put("op", "rename");
        op.put("range", Arrays.asList(1L, 2L, 3L, 4L));
        List<Object> ops = Arrays.asList(op);
        assertEquals("[\n  {\n    \"op\": \"rename\",\n    \"range\": [\n      1,\n      2,\n      3,\n      4\n    ]\n  }\n]",
                Json.writePretty(ops));
    }

    @Test
    void rejectsMalformedInput() {
        assertThrows(IllegalArgumentException.class, () -> Json.parse("{\"a\": }"));
        assertThrows(IllegalArgumentException.class, () -> Json.parse("[1] x"));
        assertThrows(IllegalArgumentException.class, () -> Json.parse("{\"a\":1,\"a\":2}"));
    }
}
