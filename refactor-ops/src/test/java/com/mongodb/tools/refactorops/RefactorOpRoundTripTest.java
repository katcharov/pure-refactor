package com.mongodb.tools.refactorops;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RefactorOpRoundTripTest {

    @Test
    void roundTripsKeyOrderAndParams() throws Exception {
        String json = "[{\"op\":\"change_signature\",\"file\":\"a/B.java\",\"anchor\":\"B#m(int,String)\",\"range\":[3,5,3,6],"
                + "\"order\":[\"s\",\"i\"]}]";
        List<RefactorOp> ops = RefactorOp.listFromJson(json);
        assertArrayEquals(new int[] {3, 5, 3, 6}, ops.get(0).getRange());
        assertEquals(json, "[" + ops.get(0).toJson() + "]");
    }

    @Test
    void rejectsBadOps() {
        assertThrows(RefactorException.class, () -> RefactorOp.listFromJson("[]"));
        assertThrows(RefactorException.class, () -> RefactorOp.listFromJson(
                "[{\"op\":\"teleport\",\"file\":\"f\",\"anchor\":\"A\",\"range\":[1,1,1,1]}]"));
        assertThrows(RefactorException.class, () -> RefactorOp.listFromJson(
                "[{\"op\":\"rename\",\"file\":\"f\",\"anchor\":\"A\",\"range\":[2,1,1,1]}]"));
        assertThrows(RefactorException.class, () -> RefactorOp.listFromJson(
                "[{\"op\":\"rename\",\"file\":\"f\",\"range\":[1,1,1,1]}]"));
    }
}
