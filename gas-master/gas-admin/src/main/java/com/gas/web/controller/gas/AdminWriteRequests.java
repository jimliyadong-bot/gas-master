package com.gas.web.controller.gas;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Date;
import java.util.HexFormat;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import com.gas.common.exception.ServiceException;

/** The business change and its replay receipt commit together on the same datasource. */
@Service
public class AdminWriteRequests {
    private final JdbcTemplate jdbc;

    public AdminWriteRequests(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    private record Receipt(String hash, Long result) {}

    @Transactional(propagation = Propagation.MANDATORY)
    public long execute(long actor, String operation, String id, Supplier<Long> action, Object... fields) {
        if (actor <= 0 || id == null || !id.matches("[0-9a-f]{32}"))
            throw new ServiceException("提交编号无效，请重新打开表单");
        String hash = fingerprint(fields);
        jdbc.update("""
                insert into gas_admin_write_request(actor_id,operation,request_id,payload_hash) values(?,?,?,?)
                on duplicate key update request_id=gas_admin_write_request.request_id
                """, actor, operation, id, hash);
        Receipt row = jdbc.queryForObject("""
                select payload_hash,result_id from gas_admin_write_request
                where actor_id=? and operation=? and request_id=? for update
                """, (rs, index) -> new Receipt(rs.getString(1), rs.getObject(2, Long.class)), actor, operation, id);
        if (row == null) throw new IllegalStateException("Missing write receipt");
        if (!row.hash().equals(hash)) throw new ServiceException("提交编号已用于其他内容，请按原记录核对");
        if (row.result() != null) return row.result();
        Long result = action.get();
        if (result == null || result <= 0 || jdbc.update("""
                update gas_admin_write_request set result_id=?
                where actor_id=? and operation=? and request_id=? and result_id is null
                """, result, actor, operation, id) != 1)
            throw new IllegalStateException("Missing business result or write receipt");
        return result;
    }

    // Length prefixes distinguish null, empty strings and embedded separators.
    static String fingerprint(Object... fields) {
        StringBuilder data = new StringBuilder();
        for (Object field : fields) {
            if (field == null) { data.append("-1:"); continue; }
            String value;
            if (field instanceof BigDecimal amount) value = amount.stripTrailingZeros().toPlainString();
            else if (field instanceof Date date) value = Long.toString(date.getTime());
            else value = field.toString();
            data.append(value.length()).append(':').append(value);
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
