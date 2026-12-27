CREATE INDEX operation_event_actor_user_id ON operation_event(actor_user_id);
CREATE INDEX operation_event_idx_event_subject ON operation_event(subject_type,subject_id,id);
CREATE INDEX domain_event_outbox_idx_domain_outbox_pending ON domain_event_outbox(event_type,status,id);
CREATE INDEX domain_event_outbox_idx_domain_due ON domain_event_outbox(status,delivery_channel,deliver_at,id);
CREATE INDEX event_receipt_idx_processed ON event_receipt(processed_at);
CREATE INDEX fact_trace_idx_fact_request ON fact_trace(request_id);
CREATE INDEX index_work_ix_index_work_due ON index_work(available_at,id);
CREATE INDEX index_work_ix_index_work_generation ON index_work(generation,id);
