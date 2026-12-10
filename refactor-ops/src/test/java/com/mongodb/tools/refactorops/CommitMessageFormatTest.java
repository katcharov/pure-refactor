package com.mongodb.tools.refactorops;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommitMessageFormatTest {

    static String resource(final String name) throws IOException {
        try (InputStream in = CommitMessageFormatTest.class.getResourceAsStream("/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void parsesARecordedCommitAndFormatsItBackByteForByte() throws Exception {
        String message = resource("recorded-change-signature.msg");
        CommitMessageFormat.Parsed parsed = CommitMessageFormat.parse(message);
        RefactorOpsBlock block = parsed.getBlock();
        assertTrue(parsed.hasPrefix());
        assertEquals("intellij", block.getEngineName());
        assertEquals("0.6.1", block.getEngineVersion());
        assertTrue(block.getConfigDigest().endsWith(";classpath=9c1f0b55d3e2a7b4"));
        assertEquals("change_signature", block.getOps().get(0).getOp());
        String subject = parsed.getSubject().substring(CommitMessageFormat.PREFIX.length());
        String body = "recipient, message, callback (callback last), the order of send, so the two\n"
                + "read as a pair.";
        assertEquals(message.trim() + "\n", CommitMessageFormat.format(subject, body, block));
    }

    @Test
    void formatsAMultiOpRecordWithoutBody() throws Exception {
        String message = resource("recorded-extract-method.msg");
        CommitMessageFormat.Parsed parsed = CommitMessageFormat.parse(message);
        assertEquals(3, parsed.getBlock().getOps().size());
        assertEquals(message.trim() + "\n", CommitMessageFormat.format(parsed.getSubject(), null, parsed.getBlock()));
    }

    @Test
    void ordinaryCommitHasNoBlock() throws Exception {
        CommitMessageFormat.Parsed parsed = CommitMessageFormat.parse("Fix a thing\n\nBody.\n");
        assertNull(parsed.getBlock());
        assertFalse(parsed.hasPrefix());
    }

    @Test
    void malformedBlocksAreErrors() {
        assertThrows(RefactorException.class, () -> CommitMessageFormat.parse("PureRefactor: x\n\nRefactor-Ops-Version: 1\n"));
        assertThrows(RefactorException.class, () -> CommitMessageFormat.parse("x\n\n```refactor-ops\n[]\n```\n"));
        assertThrows(RefactorException.class, () -> CommitMessageFormat.parse(
                "x\n\nRefactor-Ops-Version: 1\nRefactor-Engine: e@1\n\n```refactor-ops\n[ nope ]\n```\n"));
    }

    @Test
    void prefixIsIdempotent() {
        assertEquals("PureRefactor: a", CommitMessageFormat.prefixed("PureRefactor: a"));
        assertEquals("PureRefactor: a", CommitMessageFormat.prefixed("a"));
    }
}
