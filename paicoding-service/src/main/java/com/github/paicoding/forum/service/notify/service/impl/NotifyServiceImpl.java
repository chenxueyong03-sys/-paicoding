package com.github.paicoding.forum.service.notify.service.impl;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.github.paicoding.forum.api.model.context.ReqInfoContext;
import com.github.paicoding.forum.api.model.enums.NotifyStatEnum;
import com.github.paicoding.forum.api.model.enums.NotifyTypeEnum;
import com.github.paicoding.forum.api.model.vo.PageListVo;
import com.github.paicoding.forum.api.model.vo.PageParam;
import com.github.paicoding.forum.api.model.vo.notify.dto.NotifyMsgDTO;
import com.github.paicoding.forum.core.cache.RedisClient;
import com.github.paicoding.forum.service.notify.repository.dao.NotifyMsgDao;
import com.github.paicoding.forum.service.notify.repository.entity.NotifyMsgDO;
import com.github.paicoding.forum.service.notify.service.NotifyService;
import com.github.paicoding.forum.service.user.repository.entity.UserFootDO;
import com.github.paicoding.forum.service.user.service.UserRelationService;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;

import jakarta.annotation.Resource;
import java.util.*;
import java.util.stream.Collectors;

/**
 * @author XuYifei
 * @date 2024/07/11
 */
@Service
public class NotifyServiceImpl implements NotifyService {
    private static final String UNREAD_PREFIX = "notify_unread:";

    @Resource
    private NotifyMsgDao notifyMsgDao;

    @Resource
    private UserRelationService userRelationService;

    {
        System.out.println("####NotifyServiceImpl#####");
    }

    @Override
    public int queryUserNotifyMsgCount(Long userId) {
        return queryUnreadCounts(userId).values().stream().mapToInt(Integer::intValue).sum();
    }

    /**
     * 查询消息通知列表
     *
     * @return
     */
    @Override
    public PageListVo<NotifyMsgDTO> queryUserNotices(Long userId, NotifyTypeEnum type, PageParam page) {
        List<NotifyMsgDTO> list = notifyMsgDao.listNotifyMsgByUserIdAndType(userId, type, page);
        if (CollectionUtils.isEmpty(list)) {
            return PageListVo.emptyVo();
        }

        // 设置消息为已读状态，并同步扣减 Redis 未读数
        notifyMsgDao.updateNotifyMsgToRead(list);
        decrUnreadForReadList(userId, list);
        // 更新全局总的消息数
        ReqInfoContext.getReqInfo().setMsgNum(queryUserNotifyMsgCount(userId));
        // 更新当前登录用户对粉丝的关注状态
        updateFollowStatus(userId, list);
        return PageListVo.newVo(list, page.getPageSize());
    }

    @Override
    public IPage<NotifyMsgDTO> queryUserNotices(Long userId, NotifyTypeEnum type, int currentPage, int pageSize) {
        IPage<NotifyMsgDTO> notifyMsgDTOIPage = notifyMsgDao.listNotifyMsgByUserIdAndType(userId, type, currentPage, pageSize);
        if (CollectionUtils.isEmpty(notifyMsgDTOIPage.getRecords())) {
            return notifyMsgDTOIPage;
        }
        // 设置消息为已读状态，并同步扣减 Redis 未读数
        notifyMsgDao.updateNotifyMsgToRead(notifyMsgDTOIPage.getRecords());
        decrUnreadForReadList(userId, notifyMsgDTOIPage.getRecords());
        // 更新全局总的消息数
        ReqInfoContext.getReqInfo().setMsgNum(queryUserNotifyMsgCount(userId));
        // 更新当前登录用户对粉丝的关注状态
        updateFollowStatus(userId, notifyMsgDTOIPage.getRecords());

        return notifyMsgDTOIPage;
    }

    private void updateFollowStatus(Long userId, List<NotifyMsgDTO> list) {
        List<Long> targetUserIds = list.stream().filter(s -> s.getType() == NotifyTypeEnum.FOLLOW.getType()).map(NotifyMsgDTO::getOperateUserId).collect(Collectors.toList());
        if (targetUserIds.isEmpty()) {
            return;
        }

        // 查询userId已经关注过的用户列表；并将对应的msg设置为true，表示已经关注过了；不需要再关注
        Set<Long> followedUserIds = userRelationService.getFollowedUserId(targetUserIds, userId);
        list.forEach(notify -> {
            if (followedUserIds.contains(notify.getOperateUserId())) {
                notify.setMsg("true");
            } else {
                notify.setMsg("false");
            }
        });
    }

    @Override
    public Map<String, Integer> queryUnreadCounts(long userId) {
        String key = UNREAD_PREFIX + userId;
        Map<String, Integer> cache = RedisClient.hGetAll(key, Integer.class);
        Map<String, Integer> ans = new LinkedHashMap<>();
        if (cache.isEmpty()) {
            // Redis 未命中时从 DB 回填，并把 0 值也写入，避免每次请求都查 DB
            Map<Integer, Integer> dbCount = notifyMsgDao.groupCountByUserIdAndStat(userId, NotifyStatEnum.UNREAD.getStat());
            Map<String, Integer> warm = new HashMap<>();
            initCnt(NotifyTypeEnum.COMMENT, dbCount, ans);
            initCnt(NotifyTypeEnum.REPLY, dbCount, ans);
            initCnt(NotifyTypeEnum.PRAISE, dbCount, ans);
            initCnt(NotifyTypeEnum.COLLECT, dbCount, ans);
            initCnt(NotifyTypeEnum.FOLLOW, dbCount, ans);
            initCnt(NotifyTypeEnum.SYSTEM, dbCount, ans);
            ans.forEach((field, count) -> warm.put(field, count));
            RedisClient.hMSet(key, warm);
            return ans;
        }
        // 指定先后顺序，缺失字段按 0 处理
        for (NotifyTypeEnum type : new NotifyTypeEnum[]{NotifyTypeEnum.COMMENT, NotifyTypeEnum.REPLY,
                NotifyTypeEnum.PRAISE, NotifyTypeEnum.COLLECT, NotifyTypeEnum.FOLLOW, NotifyTypeEnum.SYSTEM}) {
            ans.put(unreadField(type), cache.getOrDefault(unreadField(type), 0));
        }
        return ans;
    }

    private void initCnt(NotifyTypeEnum type, Map<Integer, Integer> map, Map<String, Integer> result) {
        result.put(unreadField(type), map.getOrDefault(type.getType(), 0));
    }

    @Override
    public void incrUnread(Long userId, NotifyTypeEnum notifyType) {
        if (userId == null || notifyType == null) {
            return;
        }
        RedisClient.hIncr(UNREAD_PREFIX + userId, unreadField(notifyType), 1);
    }

    @Override
    public void decrUnread(Long userId, NotifyTypeEnum notifyType) {
        if (userId == null || notifyType == null) {
            return;
        }
        String field = unreadField(notifyType);
        Long remain = RedisClient.hIncr(UNREAD_PREFIX + userId, field, -1);
        if (remain != null && remain < 0) {
            RedisClient.hSet(UNREAD_PREFIX + userId, field, 0);
        }
    }

    @Override
    public String unreadField(NotifyTypeEnum notifyType) {
        switch (notifyType) {
            case COMMENT:
            case DELETE_COMMENT:
                return "comment";
            case REPLY:
            case DELETE_REPLY:
                return "reply";
            case PRAISE:
            case CANCEL_PRAISE:
                return "praise";
            case COLLECT:
            case CANCEL_COLLECT:
                return "collect";
            case FOLLOW:
            case CANCEL_FOLLOW:
                return "follow";
            case SYSTEM:
            case REGISTER:
            case BIND:
            case LOGIN:
            default:
                return "system";
        }
    }

    /**
     * 列表中的未读消息被标记为已读后，按类型扣减 Redis 未读数
     */
    private void decrUnreadForReadList(Long userId, List<NotifyMsgDTO> list) {
        Map<Integer, Long> unreadByType = list.stream()
                .filter(item -> Objects.equals(item.getState(), NotifyStatEnum.UNREAD.getStat()))
                .collect(Collectors.groupingBy(NotifyMsgDTO::getType, Collectors.counting()));
        unreadByType.forEach((type, count) -> {
            NotifyTypeEnum notifyType = fromDbType(type);
            if (notifyType != null) {
                for (long i = 0; i < count; i++) {
                    decrUnread(userId, notifyType);
                }
            }
        });
    }

    private NotifyTypeEnum fromDbType(Integer type) {
        if (type == null) {
            return null;
        }
        switch (type) {
            case 1:
                return NotifyTypeEnum.COMMENT;
            case 2:
                return NotifyTypeEnum.REPLY;
            case 3:
                return NotifyTypeEnum.PRAISE;
            case 4:
                return NotifyTypeEnum.COLLECT;
            case 5:
                return NotifyTypeEnum.FOLLOW;
            case 6:
                return NotifyTypeEnum.SYSTEM;
            default:
                return null;
        }
    }

    @Override
    public void saveArticleNotify(UserFootDO foot, NotifyTypeEnum notifyTypeEnum) {
        NotifyMsgDO msg = new NotifyMsgDO().setRelatedId(foot.getDocumentId())
                .setNotifyUserId(foot.getDocumentUserId())
                .setOperateUserId(foot.getUserId())
                .setType(notifyTypeEnum.getType() )
                .setState(NotifyStatEnum.UNREAD.getStat())
                .setMsg("");
        NotifyMsgDO record = notifyMsgDao.getByUserIdRelatedIdAndType(msg);
        if (record == null) {
            // 若之前已经有对应的通知，则不重复记录；因为一个用户对一篇文章，可以重复的点赞、取消点赞，但是最终我们只通知一次
            notifyMsgDao.save(msg);
            incrUnread(msg.getNotifyUserId(), notifyTypeEnum);
        }
    }

}
