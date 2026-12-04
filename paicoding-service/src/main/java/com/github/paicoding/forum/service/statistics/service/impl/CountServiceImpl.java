package com.github.paicoding.forum.service.statistics.service.impl;

import com.github.paicoding.forum.api.model.vo.user.dto.ArticleFootCountDTO;
import com.github.paicoding.forum.api.model.vo.user.dto.UserStatisticInfoDTO;
import com.github.paicoding.forum.core.cache.RedisClient;
import com.github.paicoding.forum.core.util.MapUtils;
import com.github.paicoding.forum.service.article.repository.dao.ArticleDao;
import com.github.paicoding.forum.service.comment.service.CommentReadService;
import com.github.paicoding.forum.service.statistics.constants.CountConstants;
import com.github.paicoding.forum.service.statistics.service.CountService;
import com.github.paicoding.forum.service.user.repository.dao.UserDao;
import com.github.paicoding.forum.service.user.repository.dao.UserFootDao;
import com.github.paicoding.forum.service.user.repository.dao.UserRelationDao;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 计数服务，后续计数相关的可以考虑基于redis来做
 *
 * @author XuYifei
 * @date 2024-07-12
 */
@Slf4j
@Service
public class CountServiceImpl implements CountService {
    private final UserFootDao userFootDao;

    @Resource
    private UserRelationDao userRelationDao;

    @Resource
    private ArticleDao articleDao;

    @Resource
    private CommentReadService commentReadService;

    @Resource
    private UserDao userDao;

    public CountServiceImpl(UserFootDao userFootDao) {
        this.userFootDao = userFootDao;
    }

    @Override
    public ArticleFootCountDTO queryArticleCountInfoByArticleId(Long articleId) {
        ArticleFootCountDTO res = userFootDao.countArticleByArticleId(articleId);
        if (res == null) {
            res = new ArticleFootCountDTO();
        } else {
            res.setCommentCount(commentReadService.queryCommentCount(articleId));
        }
        return res;
    }


    @Override
    public ArticleFootCountDTO queryArticleCountInfoByUserId(Long userId) {
        return userFootDao.countArticleByUserId(userId);
    }

    /**
     * 查询评论的点赞数
     *
     * @param commentId
     * @return
     */
    @Override
    public Long queryCommentPraiseCount(Long commentId) {
        return userFootDao.countCommentPraise(commentId);
    }

    @Override
    public UserStatisticInfoDTO queryUserStatisticInfo(Long userId) {
        Map<String, Integer> ans = RedisClient.hGetAll(CountConstants.USER_STATISTIC_INFO + userId, Integer.class);
        if (ans.isEmpty()) {
            // 缓存未命中时从 DB 回填，避免 Redis 重启后所有用户计数都变成 0
            refreshUserStatisticInfo(userId);
            ans = RedisClient.hGetAll(CountConstants.USER_STATISTIC_INFO + userId, Integer.class);
        }
        UserStatisticInfoDTO info = new UserStatisticInfoDTO();
        info.setFollowCount(ans.getOrDefault(CountConstants.FOLLOW_COUNT, 0));
        info.setArticleCount(ans.getOrDefault(CountConstants.ARTICLE_COUNT, 0));
        info.setPraiseCount(ans.getOrDefault(CountConstants.PRAISE_COUNT, 0));
        info.setCollectionCount(ans.getOrDefault(CountConstants.COLLECTION_COUNT, 0));
        info.setReadCount(ans.getOrDefault(CountConstants.READ_COUNT, 0));
        info.setFansCount(ans.getOrDefault(CountConstants.FANS_COUNT, 0));
        return info;
    }

    @Override
    public ArticleFootCountDTO queryArticleStatisticInfo(Long articleId) {
        Map<String, Integer> ans = RedisClient.hGetAll(CountConstants.ARTICLE_STATISTIC_INFO + articleId, Integer.class);
        if (ans.isEmpty()) {
            refreshArticleStatisticInfo(articleId);
            ans = RedisClient.hGetAll(CountConstants.ARTICLE_STATISTIC_INFO + articleId, Integer.class);
        }
        ArticleFootCountDTO info = new ArticleFootCountDTO();
        info.setPraiseCount(ans.getOrDefault(CountConstants.PRAISE_COUNT, 0));
        info.setCollectionCount(ans.getOrDefault(CountConstants.COLLECTION_COUNT, 0));
        info.setCommentCount(ans.getOrDefault(CountConstants.COMMENT_COUNT, 0));
        info.setReadCount(ans.getOrDefault(CountConstants.READ_COUNT, 0));
        return info;
    }

    /**
     * 阅读计数只写 Redis，不再同步写 MySQL。
     * <p>
     * 1. article_statistic_* 提供给文章详情页实时展示；
     * 2. user_statistic_* 提供给作者主页实时展示；
     * 3. article_read_delta + article_read_dirty 用于定时批量回写 read_count 表。
     */
    @Override
    public void incrArticleReadCount(Long authorUserId, Long articleId) {
        RedisClient.PipelineAction action = RedisClient.pipelineAction()
                .add(CountConstants.ARTICLE_STATISTIC_INFO + articleId, CountConstants.READ_COUNT,
                        (connection, key, value) -> connection.hIncrBy(key, value, 1))
                .add(CountConstants.ARTICLE_READ_DELTA, String.valueOf(articleId),
                        (connection, key, value) -> connection.hIncrBy(key, value, 1))
                .add(CountConstants.ARTICLE_READ_DIRTY, String.valueOf(articleId),
                        (connection, key, value) -> connection.sAdd(key, value));
        if (authorUserId != null) {
            action.add(CountConstants.USER_STATISTIC_INFO + authorUserId, CountConstants.READ_COUNT,
                    (connection, key, value) -> connection.hIncrBy(key, value, 1));
        }
        action.execute();
    }

    /**
     * 每 30 秒把 Redis 中聚合的阅读增量批量回写 MySQL。
     * <p>
     * 使用“先读增量、成功回写后再扣减增量”的方式：如果 DB 更新失败，增量保留在 Redis 中，
     * 下一轮继续重试；回写期间新增的阅读不会被这次扣减影响。
     */
    @Scheduled(fixedDelayString = "${paicoding.read-count.flush-interval:30000}")
    public void flushArticleReadCount() {
        Set<String> dirtyArticleIds = RedisClient.sGetAll(CountConstants.ARTICLE_READ_DIRTY, String.class);
        if (dirtyArticleIds == null || dirtyArticleIds.isEmpty()) {
            return;
        }

        Map<Long, Integer> articleIdToDelta = new HashMap<>();
        List<Long> emptyIds = new ArrayList<>();
        for (String articleIdStr : dirtyArticleIds) {
            try {
                Long articleId = Long.valueOf(articleIdStr);
                Integer delta = RedisClient.hGet(CountConstants.ARTICLE_READ_DELTA, articleIdStr, Integer.class);
                if (delta == null || delta <= 0) {
                    emptyIds.add(articleId);
                } else {
                    articleIdToDelta.put(articleId, delta);
                }
            } catch (NumberFormatException e) {
                log.warn("非法的阅读计数脏数据: {}", articleIdStr);
                RedisClient.sDel(CountConstants.ARTICLE_READ_DIRTY, articleIdStr);
            }
        }

        // 已经回写过的脏 key 直接清理
        emptyIds.forEach(articleId -> RedisClient.sDel(CountConstants.ARTICLE_READ_DIRTY, articleId));

        if (articleIdToDelta.isEmpty()) {
            return;
        }

        try {
            articleDao.batchIncrReadCount(articleIdToDelta);
            articleIdToDelta.forEach((articleId, delta) -> {
                Long remain = RedisClient.hIncr(CountConstants.ARTICLE_READ_DELTA, String.valueOf(articleId), -delta);
                if (remain == null || remain <= 0) {
                    RedisClient.hDel(CountConstants.ARTICLE_READ_DELTA, String.valueOf(articleId));
                    RedisClient.sDel(CountConstants.ARTICLE_READ_DIRTY, articleId);
                }
            });
            log.info("阅读计数批量回写完成，文章数={}", articleIdToDelta.size());
        } catch (Exception e) {
            // 回写失败时不扣减 Redis 增量，保留 dirty 标记等待下一轮重试
            log.error("阅读计数批量回写失败，将在下一轮重试，文章数={}", articleIdToDelta.size(), e);
        }
    }

    /**
     * 每天4:15分执行定时任务，全量刷新用户的统计信息
     */
    @Scheduled(cron = "0 15 4 * * ?")
    public void autoRefreshAllUserStatisticInfo() {
        Long now = System.currentTimeMillis();
        log.info("开始自动刷新用户统计信息");
        Long userId = 0L;
        int batchSize = 20;
        while (true) {
            List<Long> userIds = userDao.scanUserId(userId, batchSize);
            if (userIds == null || userIds.isEmpty()) {
                break;
            }
            userIds.forEach(this::refreshUserStatisticInfo);
            userId = userIds.get(userIds.size() - 1);
            if (userIds.size() < batchSize) {
                break;
            }
        }
        log.info("结束自动刷新用户统计信息，共耗时: {}ms, maxUserId: {}", System.currentTimeMillis() - now, userId);
    }


    /**
     * 更新用户的统计信息
     *
     * @param userId
     */
    public void refreshUserStatisticInfo(Long userId) {
        // 用户的文章点赞数，收藏数，阅读计数
        ArticleFootCountDTO count = userFootDao.countArticleByUserId(userId);
        if (count == null) {
            count = new ArticleFootCountDTO();
        }

        // 获取关注数
        Long followCount = userRelationDao.queryUserFollowCount(userId);
        // 粉丝数
        Long fansCount = userRelationDao.queryUserFansCount(userId);

        // 查询用户发布的文章数
        Integer articleNum = articleDao.countArticleByUser(userId);

        String key = CountConstants.USER_STATISTIC_INFO + userId;
        RedisClient.hMSet(key, MapUtils.create(CountConstants.PRAISE_COUNT, count.getPraiseCount(),
                CountConstants.COLLECTION_COUNT, count.getCollectionCount(),
                CountConstants.READ_COUNT, count.getReadCount(),
                CountConstants.FANS_COUNT, fansCount,
                CountConstants.FOLLOW_COUNT, followCount,
                CountConstants.ARTICLE_COUNT, articleNum));

    }


    public void refreshArticleStatisticInfo(Long articleId) {
        ArticleFootCountDTO res = userFootDao.countArticleByArticleId(articleId);
        if (res == null) {
            res = new ArticleFootCountDTO();
        } else {
            res.setCommentCount(commentReadService.queryCommentCount(articleId));
        }

        // DB 尚未回写的增量也要合并进来，避免缓存重建时阅读数短暂回退
        Integer pendingDelta = RedisClient.hGet(CountConstants.ARTICLE_READ_DELTA, String.valueOf(articleId), Integer.class);
        if (pendingDelta != null && pendingDelta > 0) {
            int dbReadCount = res.getReadCount() == null ? 0 : res.getReadCount();
            res.setReadCount(dbReadCount + pendingDelta);
        }

        RedisClient.hMSet(CountConstants.ARTICLE_STATISTIC_INFO + articleId,
                MapUtils.create(CountConstants.COLLECTION_COUNT, res.getCollectionCount(),
                        CountConstants.PRAISE_COUNT, res.getPraiseCount(),
                        CountConstants.READ_COUNT, res.getReadCount(),
                        CountConstants.COMMENT_COUNT, res.getCommentCount()
                )
        );
    }
}
