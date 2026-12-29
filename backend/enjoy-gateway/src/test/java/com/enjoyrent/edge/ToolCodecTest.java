package com.enjoyrent.edge;

import com.enjoyrent.rpc.v1.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class ToolCodecTest {
    private final JsonMapper json = JsonMapper.builder().build();
    private final ToolCodec codec = new ToolCodec(json);

    @Test void readinessIsLocalAndRepeatable() {
        codec.checkSearch();
        codec.checkSearch();
        assertThrows(IllegalArgumentException.class, () -> codec.body(ToolCall.getDefaultInstance()));
    }

    @Test void noWrapperOrLossForCheckIds() {
        long key = 9007199254740993L;
        var data = ToolCall.newBuilder().setCheck(UnitIds.newBuilder().addItems(key).addItems(2)).build();
        assertEquals(json.readTree("[9007199254740993,2]"), json.readTree(codec.body(data)));
    }

    @Test void distinguishesAbsentKeywordsFromEmptyList() {
        var target = ToolReply.newBuilder();
        codec.populate(target, ToolCall.RECALL_FIELD_NUMBER, json.readTree("{\"generation\":1}"));
        assertTrue(target.getRecall().hasIncludesKeywords());
        assertFalse(target.getRecall().getIncludesKeywords());
        codec.populate(target, ToolCall.RECALL_FIELD_NUMBER, json.readTree("{\"generation\":1,\"keywords\":[]}"));
        assertTrue(target.getRecall().getIncludesKeywords());
        assertEquals(0, target.getRecall().getHitsCount());
    }

    @Test void invalidInputsStillRejected() {
        var data = ToolCall.newBuilder().setRecall(Recall.newBuilder().addVector(Float.NaN)).build();
        assertThrows(IllegalArgumentException.class, () -> codec.body(data));
        assertThrows(IllegalArgumentException.class, () -> codec.populate(ToolReply.newBuilder(),
                ToolCall.RECALL_FIELD_NUMBER, json.readTree("{\"generation\":1,\"undocumented\":true}")));
    }

    @Test void codecNeverSendsTransportCredentialsInTheBody() {
        var call = ToolCall.newBuilder().setCallback("reserved").setTrace("transport")
                .setCheck(UnitIds.newBuilder().addItems(7)).build();
        assertEquals("[7]", json.readTree(codec.body(call)).toString());
        assertThrows(SecurityException.class, () -> ToolGateway.route(call, true));
    }
}
