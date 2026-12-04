package com.github.paicoding.forum.api.model.event;

import com.github.paicoding.forum.api.model.enums.NotifyTypeEnum;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.UUID;

/**
 * 互动事件：点赞、收藏、评论、关注、注册等统一事件模型。
 * <p>
 * 通过 contentClass 保存原始内容的类型，消费端可以安全地反序列化为
 * UserFootDO / CommentDO / UserRelationDO / Long，避免直接把 Object 强转成 Map。
 *
 * @author Cxy
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class InteractionEvent implements Serializable {
    private static final long serialVersionUID = 1L;

    /**
     * 事件唯一 ID，用于消费端幂等
     */
    private String eventId;

    private NotifyTypeEnum notifyType;

    /**
     * content 的完整类名
     */
    private String contentClass;

    private Object content;

    private long timestamp;

    public static InteractionEvent of(NotifyTypeEnum notifyType, Object content) {
        return new InteractionEvent(UUID.randomUUID().toString(), notifyType,
                content == null ? null : content.getClass().getName(), content, System.currentTimeMillis());
    }
}
