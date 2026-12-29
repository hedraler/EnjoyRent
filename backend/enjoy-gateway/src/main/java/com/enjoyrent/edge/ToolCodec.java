package com.enjoyrent.edge;

import com.enjoyrent.rpc.Wire;
import com.enjoyrent.rpc.v1.*;
import com.google.protobuf.Message;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Local mapping only. No credentials, client, dispatcher, service directory or mutable request state. */
final class ToolCodec {
    private final ObjectMapper mapper;
    private final Wire wire;

    ToolCodec(ObjectMapper mapper) {
        this.mapper = mapper;
        this.wire = new Wire(mapper);
    }

    byte[] body(ToolCall call) {
        var tag = call.getInputCase().getNumber();
        var field = ToolCall.getDescriptor().findFieldByNumber(tag);
        if (field == null) throw new IllegalArgumentException("No input selected");
        return mapper.writeValueAsBytes(wire.value((Message) call.getField(field)));
    }

    void populate(ToolReply.Builder result, int tag, JsonNode data) {
        wire.set(result, tag, data);
        if (tag == ToolCall.RECALL_FIELD_NUMBER) {
            result.getRecallBuilder().setIncludesKeywords(data.has("keywords"));
        }
    }

    /** Exercise the actual IDL and JSON boundary, including optional presence and int64 map keys.
     * Only in-memory type witnesses are used. Never dispatch a synthetic query. */
    void checkSearch() {
        long key = 9007199254740993L;
        var recall = Recall.newBuilder().setGeneration(1).addVector(0.125f).addVector(-0.25f)
                .setMaxRentFen(key).setLimit(1).build();
        var query = ToolCall.newBuilder().setRecall(recall).build();
        var input = mapper.readTree(body(query));
        if (!wire.encode(Recall.newBuilder(), input).equals(recall)) {
            throw new IllegalStateException("Incompatible recall encoding");
        }
        var ids = UnitIds.newBuilder().addItems(key).build();
        if (!wire.encode(UnitIds.newBuilder(), mapper.readTree(body(ToolCall.newBuilder().setCheck(ids).build()))).equals(ids)) {
            throw new IllegalStateException("Incompatible check encoding");
        }
        var context = Context.newBuilder().setGeneration(1).setReady(true)
                .addRegions(Region.getDefaultInstance()).build();
        var hits = Recalled.newBuilder().setGeneration(1).putKeys(key, "v")
                .addHits(Hit.newBuilder().setUnitId(key).setRevision(1).setDocKey("v").setDistance(0.25))
                .setIncludesKeywords(true).build();
        var checks = Checks.newBuilder().addItems(Check.newBuilder().setUnitId(key)
                .setUnit(Unit.newBuilder().setUnitId(key).setArea(1.5)
                        .setAttributes(RentalAttributes.newBuilder().setQuiet(false)))).build();
        checkOutput(ToolCall.CONTEXT_FIELD_NUMBER, context);
        checkOutput(ToolCall.RECALL_FIELD_NUMBER, hits);
        checkOutput(ToolCall.CHECK_FIELD_NUMBER, checks);
    }

    private void checkOutput(int tag, Message expected) {
        var result = ToolReply.newBuilder();
        var json = mapper.readTree(mapper.writeValueAsBytes(wire.value(expected)));
        populate(result, tag, json);
        if (!result.build().getField(Wire.field(result, tag)).equals(expected)) {
            throw new IllegalStateException("Incompatible tool reply " + tag);
        }
    }
}
