package com.github.paicoding.forum.service.statistics.constants;

/**
 * 用户相关的常量信息
 *
 * @author XuYifei
 * @date 2024-07-12
 */
public interface CountConstants {

    /**
     * 用户相关统计信息
     */
    String USER_STATISTIC_INFO = "user_statistic_";
    /**
     * 文章相关统计信息
     */
    String ARTICLE_STATISTIC_INFO = "article_statistic_";
    /**
     * 关注数
     */
    String FOLLOW_COUNT = "followCount";

    /**
     * 粉丝数
     */
    String FANS_COUNT = "fansCount";

    /**
     * 已发布文章数
     */
    String ARTICLE_COUNT = "articleCount";

    /**
     * 文章点赞数
     */
    String PRAISE_COUNT = "praiseCount";

    /**
     * 文章被阅读数
     */
    String READ_COUNT = "readCount";

    /**
     * 待回写 DB 的文章阅读增量（hash: articleId -> delta）
     */
    String ARTICLE_READ_DELTA = "article_read_delta";

    /**
     * 有待回写阅读增量的文章集合，定时任务只扫描这个集合
     */
    String ARTICLE_READ_DIRTY = "article_read_dirty";

    /**
     * 文章被收藏数
     */
    String COLLECTION_COUNT = "collectionCount";

    /**
     * 评论数
     */
    String COMMENT_COUNT = "commentCount";
}
