package com.enjoyrent.transport;

public record NoticeDelivery(long recipient,long eventId,String type,long subject,String action,String audience,
        String title,Long booking,Long contract,String home) {
    public record Visible(long eventId,long recipient,long noticeId,long visibleAt) {}
}
