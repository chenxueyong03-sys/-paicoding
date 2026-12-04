package com.github.paicoding.forum.service.article.cache;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.paicoding.forum.api.model.vo.article.dto.ArticleDTO;
import com.github.paicoding.forum.api.model.vo.comment.dto.TopCommentDTO;
import com.github.paicoding.forum.api.model.vo.recommend.SideBarDTO;
import com.github.paicoding.forum.core.cache.RedisClient;
import com.github.paicoding.forum.core.config.ArticleCacheProperties;
import com.github.paicoding.forum.service.article.repository.entity.ColumnArticleDO;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * @program: pai_coding
 * @description: 管理文章相关信息的缓存
 * @author: XuYifei
 * @create: 2024-10-24
 */

@Component
@EnableConfigurationProperties(ArticleCacheProperties.class)
public class ArticleCacheManager {

    @Autowired
    private ArticleCacheProperties articleCacheProperties;

    public static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    public static final String ARTICLE_SCORE_PREFIX = "article_score:";

    public static final String ARTICLE_INFO_PREFIX = "article_info:";

    public static final String ARTICLE_CONTENT_PREFIX = "article_content:";

    public static final String ARTICLE_COLUMN_RELATION_PREFIX = "article_column_relation:";

    public static final String ARTICLE_COMMENTS_PREFIX = "article_comments:";

    public static final String ARTICLE_HOT_COMMENT_PREFIX = "article_hot_comment:";

    /**
     * 空值缓存，防止缓存穿透
     */
    public static final String ARTICLE_INFO_NULL_PREFIX = "article_info_null:";

    /**
     * 缓存重建锁，防止热点文章失效瞬间大量请求同时打到 DB
     */
    public static final String ARTICLE_REBUILD_LOCK_PREFIX = "article_info_rebuild_lock:";

    /**
     * 进程内一级缓存，热点文章在单机内不再访问 Redis。
     * 只缓存 10 秒，兼顾热点性能与多实例下的数据新鲜度。
     */
    private final Cache<Long, ArticleDTO> localArticleCache = Caffeine.newBuilder()
            .maximumSize(1000)
            .expireAfterWrite(10, TimeUnit.SECONDS)
            .build();


    /**
     * 获取文章的评分
     * @param articleId
     * @return
     */
    public Double getArticleScore(long articleId) {
        Double score = RedisClient.zScore(ARTICLE_SCORE_PREFIX, String.valueOf(articleId));
        return score == null ? 0 : score;
    }

    /**
     * 设置文章的评分
     * @param articleId
     * @param score
     * @return 返回新的评分
     */
    public Double setArticleScore(long articleId, int score) {
        RedisClient.expire(ARTICLE_SCORE_PREFIX, articleCacheProperties.getExpireSeconds());
        return RedisClient.zIncrBy(ARTICLE_SCORE_PREFIX, String.valueOf(articleId), score);
    }

    public boolean isArticleColumnArticleExist(long articleId){
        return RedisClient.exists(ARTICLE_COLUMN_RELATION_PREFIX + articleId);
    }

    public void setColumnArticle(long articleId, ColumnArticleDO columnArticleDO){
        RedisClient.setObject(ARTICLE_COLUMN_RELATION_PREFIX + articleId, columnArticleDO,
                articleCacheProperties.getExpireSeconds());
    }

    public ColumnArticleDO getColumnArticle(long articleId) {
        Object value = RedisClient.getObject(ARTICLE_COLUMN_RELATION_PREFIX + articleId);
        if(value != null){
            return OBJECT_MAPPER.convertValue(value, ColumnArticleDO.class);
        }
        return null;
    }


    public ArticleDTO getArticleInfo(long articleId) {
        // 1. 一级缓存：Caffeine。必须深拷贝，避免不同请求把用户相关的点赞/收藏状态写进缓存对象
        ArticleDTO local = localArticleCache.getIfPresent(articleId);
        if (local != null) {
            return OBJECT_MAPPER.convertValue(local, ArticleDTO.class);
        }

        // 2. 二级缓存：Redis
        Object value = RedisClient.getObject(ARTICLE_INFO_PREFIX + articleId);
        if (value != null) {
            ArticleDTO article = OBJECT_MAPPER.convertValue(value, ArticleDTO.class);
            localArticleCache.put(articleId, OBJECT_MAPPER.convertValue(article, ArticleDTO.class));
            return article;
        }
        return null;
    }

    public void setArticleInfo(long articleId, ArticleDTO articleDTO) {
        if (articleDTO == null) {
            return;
        }
        localArticleCache.put(articleId, OBJECT_MAPPER.convertValue(articleDTO, ArticleDTO.class));
        // TTL 增加随机抖动，避免同一批热点文章同时失效
        long ttl = articleCacheProperties.getExpireSeconds()
                + ThreadLocalRandom.current().nextInt(300);
        RedisClient.setObject(ARTICLE_INFO_PREFIX + articleId, articleDTO, ttl);
    }

    /**
     * 缓存空值，防止恶意请求反复穿透到 DB
     */
    public void setNullArticleInfo(long articleId) {
        RedisClient.setStrWithExpire(ARTICLE_INFO_NULL_PREFIX + articleId, "1", 60L);
    }

    public boolean isNullCached(long articleId) {
        return Boolean.TRUE.equals(RedisClient.exists(ARTICLE_INFO_NULL_PREFIX + articleId));
    }

    /**
     * 尝试获取文章缓存重建锁。只有拿到锁的实例才回源 DB，其余请求短暂等待后重试读缓存。
     */
    public boolean tryLockArticleRebuild(long articleId) {
        return Boolean.TRUE.equals(RedisClient.setIfAbsent(ARTICLE_REBUILD_LOCK_PREFIX + articleId, "1", 10L));
    }

    public void unlockArticleRebuild(long articleId) {
        RedisClient.del(ARTICLE_REBUILD_LOCK_PREFIX + articleId);
    }

    /**
     * 获取文章的热评缓存
     * @param articleId
     * @return
     * @throws JsonProcessingException
     */
    public TopCommentDTO getHotComment(long articleId) throws JsonProcessingException {
        String hotCommentStr = RedisClient.getStr(ARTICLE_HOT_COMMENT_PREFIX + articleId);

        return OBJECT_MAPPER.readValue(hotCommentStr, TopCommentDTO.class);
    }

    /**
     * 设置文章的热评缓存
     * @param articleId
     * @param hotComment
     * @throws JsonProcessingException
     */
    public void setHotComment(long articleId, TopCommentDTO hotComment) throws JsonProcessingException {
        RedisClient.setStrWithExpire(ARTICLE_HOT_COMMENT_PREFIX + articleId,
                OBJECT_MAPPER.writeValueAsString(hotComment), articleCacheProperties.getExpireSeconds());
    }

    /**
     * 获取文章评论的缓存
     * @param articleId
     * @return
     * @throws JsonProcessingException
     */
    public List<TopCommentDTO> getComments(long articleId) throws JsonProcessingException {
        String commentsStr = RedisClient.getStr(ARTICLE_COMMENTS_PREFIX + articleId);
        return OBJECT_MAPPER.readValue(commentsStr, List.class);
    }

    /**
     * 设置文章评论的缓存
     * @param articleId
     * @param comments
     * @throws JsonProcessingException
     */
    public void setComments(long articleId, List<TopCommentDTO> comments) throws JsonProcessingException {
        RedisClient.setStrWithExpire(ARTICLE_COMMENTS_PREFIX + articleId,
                OBJECT_MAPPER.writeValueAsString(comments), articleCacheProperties.getExpireSeconds());
    }

    public List<SideBarDTO> getSideBarItems(long articleId, long userId) throws JsonProcessingException {
        String sideBarItemsStr = RedisClient.getStr(ARTICLE_COMMENTS_PREFIX + articleId + "_" + userId);
        return OBJECT_MAPPER.readValue(sideBarItemsStr, List.class);
    }

    public void setSideBarItems(long articleId, long userId, List<SideBarDTO> sideBarItems) throws JsonProcessingException {
        RedisClient.setStrWithExpire(ARTICLE_COMMENTS_PREFIX + articleId + "_" + userId,
                OBJECT_MAPPER.writeValueAsString(sideBarItems), articleCacheProperties.getExpireSeconds());
    }

    /**
     * 删除文章信息缓存
     * @param articleId
     */
    public void delArticleInfo(long articleId) {
        localArticleCache.invalidate(articleId);
        RedisClient.delObject(ARTICLE_INFO_PREFIX + articleId);
        RedisClient.del(ARTICLE_INFO_NULL_PREFIX + articleId);
        // 文章内容、评论、热评同样可能过期，统一失效，避免详情页出现旧内容
        RedisClient.del(ARTICLE_CONTENT_PREFIX + articleId);
        RedisClient.del(ARTICLE_COMMENTS_PREFIX + articleId);
        RedisClient.del(ARTICLE_HOT_COMMENT_PREFIX + articleId);
    }

}
