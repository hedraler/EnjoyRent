package com.enjoyrent.infrastructure.checkpoint;

import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.transport.Display.Revisions;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.function.LongFunction;

/** 按主键游标读取固定长度的二元组。调用方负责确定本库的读快照。 */
public final class VersionDigest {
    private VersionDigest() {}

    public static Revisions measure(LongFunction<List<Row>> readAfter) {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        var buffer = ByteBuffer.allocate(2 * Long.BYTES);
        long after = 0;
        long count = 0;
        while (true) {
            var rows = readAfter.apply(after);
            if (rows.isEmpty()) break;
            for (var row : rows) {
                long id = row.number("object_id");
                long version = row.number("version");
                if (id <= after || version < 0) throw new IllegalStateException("快照版本或顺序无效");
                buffer.clear();
                buffer.putLong(id).putLong(version);
                digest.update(buffer.array());
                count++;
                after = id;
            }
        }
        return new Revisions(count, HexFormat.of().formatHex(digest.digest()));
    }
}
