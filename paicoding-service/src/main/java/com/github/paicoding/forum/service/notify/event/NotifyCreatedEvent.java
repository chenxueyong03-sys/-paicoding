package com.github.paicoding.forum.service.notify.event;

import com.github.paicoding.forum.service.notify.repository.entity.NotifyMsgDO;
import lombok.Getter;
import org.springframework.context.ApplicationEvent;

/**
 * 通知落库成功后发布，Web 层监听后通过 WebSocket 实时推送。
 */
@Getter
public class NotifyCreatedEvent extends ApplicationEvent {

    private final NotifyMsgDO notifyMsg;

    public NotifyCreatedEvent(Object source, NotifyMsgDO notifyMsg) {
        super(source);
        this.notifyMsg = notifyMsg;
    }
}
