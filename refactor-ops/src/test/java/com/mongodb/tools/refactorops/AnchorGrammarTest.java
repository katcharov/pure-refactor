package com.mongodb.tools.refactorops;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnchorGrammarTest {

    @Test
    void parsesNestedClassMethod() {
        AnchorGrammar grammar = AnchorGrammar.parse("DefaultServer.AsyncOperationCountTrackingConnection#decorate(DefaultServer,AsyncConnection)");
        assertEquals(Arrays.asList("DefaultServer", "AsyncOperationCountTrackingConnection"), grammar.getClassPath());
        assertEquals("decorate", grammar.getMemberName());
        assertEquals(Arrays.asList("DefaultServer", "AsyncConnection"), grammar.getParamTypes());
        assertTrue(grammar.isMethod());
    }

    @Test
    void parsesFieldClassAndNoArgMethod() {
        assertTrue(AnchorGrammar.parse("Sample#LIMIT").isField());
        assertNull(AnchorGrammar.parse("Sample").getMemberName());
        assertEquals(0, AnchorGrammar.parse("Greeter#oldName()").getParamTypes().size());
    }

    @Test
    void keepsTypeArgumentsTogether() {
        assertEquals(Arrays.asList("CommandMessage", "Decoder<T>", "OperationContext"),
                AnchorGrammar.parse("InternalStreamConnection#sendAndReceiveInternal(CommandMessage,Decoder<T>,OperationContext)").getParamTypes());
        assertEquals(Arrays.asList("Map<K, V>", "int"), AnchorGrammar.parse("A#m(Map<K, V>,int)").getParamTypes());
    }

    @Test
    void rejectsMalformedAnchors() {
        assertThrows(IllegalArgumentException.class, () -> AnchorGrammar.parse(""));
        assertThrows(IllegalArgumentException.class, () -> AnchorGrammar.parse("A#b#c"));
        assertThrows(IllegalArgumentException.class, () -> AnchorGrammar.parse("A#m(int"));
        assertThrows(IllegalArgumentException.class, () -> AnchorGrammar.parse("A.#m()"));
        assertThrows(IllegalArgumentException.class, () -> AnchorGrammar.parse("A#m(int,)"));
    }
}
