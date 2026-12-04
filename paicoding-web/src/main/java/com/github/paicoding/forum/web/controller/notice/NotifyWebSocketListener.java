package com.github.paicoding.forum.web.controller.notice;

import com.github.paicoding.forum.service.notify.event.NotifyCreatedEvent;
import com.github.paicoding.forum.service.notify.repository.entity.NotifyMsgDO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * 通知实时推送：通知落库后推送到 /topic/notice/{userId}。
 * 前端登录后连接 /ws/notice 并订阅该 topic，即可实时更新未读角标。
 *
 * @author Cxy
 */
@Slf4j
@Component
public class NotifyWebSocketListener {

    private final SimpMessagingTemplate messagingTemplate;

    public NotifyWebSocketListener(SimpMessagingTemplate messagingTemplate) {
        this.messagingTemplate = messagingTemplate;
    }

    @EventListener
    public void onNotifyCreated(NotifyCreatedEvent event) {
        NotifyMsgDO msg = event.getNotifyMsg();
        if (msg == null || msg.getNotifyUserId() == null) {
            return;
        }
        Map<String, Object> payload = new HashMap<>();
        payload.put("msgId", msg.getId());
        payload.put("type", msg.getType());
        payload.put("msg", msg.getMsg());
        payload.put("relatedId", msg.getRelatedId());
        payload.put("operateUserId", msg.getOperateUserId());
        payload.put("notifyUserId", msg.getNotifyUserId());
        payload.put("timestamp", System.currentTimeMillis());

        String destination = "/topic/notice/" + msg.getNotifyUserId();
        messagingTemplate.convertAndSend(destination, payload);
        log.debug("通知 WebSocket 推送完成, userId={}, msgId={}", msg.getNotifyUserId(), msg.getId());
    }
}
