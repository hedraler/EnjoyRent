-- MySQL 8.4 新增双方改约的最新提案。既有预约保持不变，历史操作保留在 operation_event。
CREATE TABLE IF NOT EXISTS booking_reschedule (
 booking_id BIGINT PRIMARY KEY,
 requested_starts_at TIMESTAMP(3) NOT NULL COMMENT '原始预约时间用于创建请求重放',
 proposed_by_user_id BIGINT NOT NULL,
 starts_at TIMESTAMP(3) NOT NULL,
 reason VARCHAR(500) NOT NULL,
 status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 CONSTRAINT fk_reschedule_booking FOREIGN KEY(booking_id) REFERENCES booking(id),
 CONSTRAINT fk_reschedule_proposer FOREIGN KEY(proposed_by_user_id) REFERENCES app_user(id),
 CONSTRAINT ck_reschedule_status CHECK(status IN ('PENDING','ACCEPTED','REJECTED','WITHDRAWN','INVALIDATED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
