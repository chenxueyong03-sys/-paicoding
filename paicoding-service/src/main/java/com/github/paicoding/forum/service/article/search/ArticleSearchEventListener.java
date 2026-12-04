package com.github.paicoding.forum.service.article.search;

import com.github.paicoding.forum.api.model.enums.ArticleEventEnum;
import com.github.paicoding.forum.api.model.enums.PushStatusEnum;
import com.github.paicoding.forum.api.model.enums.YesOrNoEnum;
import com.github.paicoding.forum.api.model.event.ArticleMsgEvent;
import com.github.paicoding.forum.service.article.repository.entity.ArticleDO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Objects;

/**
 * 文章变更后同步 ES 索引。
 * <p>
 * 使用 AFTER_COMMIT 避免事务回滚后 ES 中出现脏数据；
 * fallbackExecution=true 兼容没有事务的调用场景。
 *
 * @author Cxy
 */
@Slf4j
@Component
public class ArticleSearchEventListener {

    private final ArticleSearchService articleSearchService;

    public ArticleSearchEventListener(ArticleSearchService articleSearchService) {
        this.articleSearchService = articleSearchService;
    }

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onArticleChanged(ArticleMsgEvent<ArticleDO> event) {
        if (!articleSearchService.enabled() || event.getContent() == null) {
            return;
        }
        ArticleEventEnum type = event.getType();
        ArticleDO article = event.getContent();
        Long articleId = article.getId();
        try {
            // 双重保险：只有上线且未删除的文章才允许进入索引
            if (type == ArticleEventEnum.ONLINE
                    && Objects.equals(article.getStatus(), PushStatusEnum.ONLINE.getCode())
                    && !Objects.equals(article.getDeleted(), YesOrNoEnum.YES.getCode())) {
                articleSearchService.indexArticle(article);
            } else if (type == ArticleEventEnum.OFFLINE
                    || type == ArticleEventEnum.DELETE
                    || type == ArticleEventEnum.REVIEW) {
                articleSearchService.deleteArticle(articleId);
            }
        } catch (Exception e) {
            log.error("同步文章 ES 索引失败, articleId={}, type={}", articleId, type, e);
        }
    }
}
