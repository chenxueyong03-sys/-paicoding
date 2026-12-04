package com.github.paicoding.forum.service.article.search;

import com.github.paicoding.forum.api.model.vo.PageParam;
import com.github.paicoding.forum.api.model.vo.article.dto.SimpleArticleDTO;
import com.github.paicoding.forum.service.article.repository.entity.ArticleDO;

import java.util.List;

/**
 * 文章 Elasticsearch 检索服务。
 * <p>
 * 默认关闭，只有 elasticsearch.open=true 且 RestHighLevelClient 可用时才生效；
 * 关闭或 ES 异常时由调用方回退到 MySQL LIKE 查询。
 *
 * @author Cxy
 */
public interface ArticleSearchService {

    boolean enabled();

    void indexArticle(ArticleDO article);

    void deleteArticle(Long articleId);

    /**
     * 搜索下拉框，返回 id + title
     *
     * @return null 表示 ES 不可用，调用方需要回退 SQL
     */
    List<SimpleArticleDTO> searchSimple(String key, int limit);

    /**
     * 完整搜索，返回按相关度排序的文章 ID
     *
     * @return null 表示 ES 不可用，调用方需要回退 SQL
     */
    List<Long> searchIds(String key, PageParam page);

    /**
     * 全量重建索引
     */
    void rebuildIndex();
}
