package com.github.paicoding.forum.service.article.search.impl;

import com.github.paicoding.forum.api.model.enums.PushStatusEnum;
import com.github.paicoding.forum.api.model.enums.YesOrNoEnum;
import com.github.paicoding.forum.api.model.vo.PageParam;
import com.github.paicoding.forum.api.model.vo.article.dto.SimpleArticleDTO;
import com.github.paicoding.forum.service.article.repository.dao.ArticleDao;
import com.github.paicoding.forum.service.article.repository.entity.ArticleDO;
import com.github.paicoding.forum.service.article.search.ArticleSearchService;
import com.github.paicoding.forum.service.constant.EsFieldConstant;
import com.github.paicoding.forum.service.constant.EsIndexConstant;
import lombok.extern.slf4j.Slf4j;
import org.elasticsearch.action.admin.indices.create.CreateIndexRequest;
import org.elasticsearch.action.admin.indices.delete.DeleteIndexRequest;
import org.elasticsearch.action.admin.indices.get.GetIndexRequest;
import org.elasticsearch.action.delete.DeleteRequest;
import org.elasticsearch.action.index.IndexRequest;
import org.elasticsearch.action.search.SearchRequest;
import org.elasticsearch.action.search.SearchResponse;
import org.elasticsearch.client.RequestOptions;
import org.elasticsearch.client.RestHighLevelClient;
import org.elasticsearch.common.xcontent.XContentType;
import org.elasticsearch.index.query.QueryBuilders;
import org.elasticsearch.search.SearchHit;
import org.elasticsearch.search.builder.SearchSourceBuilder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 基于 ES 6.8 RestHighLevelClient 的文章检索实现。
 *
 * @author Cxy
 */
@Slf4j
@Service
public class ArticleSearchServiceImpl implements ArticleSearchService {

    private static final String TYPE = "article";

    private final ObjectProvider<RestHighLevelClient> clientProvider;
    private final ArticleDao articleDao;

    @Value("${elasticsearch.open:false}")
    private boolean openES;

    public ArticleSearchServiceImpl(ObjectProvider<RestHighLevelClient> clientProvider, ArticleDao articleDao) {
        this.clientProvider = clientProvider;
        this.articleDao = articleDao;
    }

    @Override
    public boolean enabled() {
        return openES && clientProvider.getIfAvailable() != null;
    }

    @Override
    public void indexArticle(ArticleDO article) {
        if (!enabled() || article == null || article.getId() == null
                || !Objects.equals(article.getStatus(), PushStatusEnum.ONLINE.getCode())
                || Objects.equals(article.getDeleted(), YesOrNoEnum.YES.getCode())) {
            return;
        }
        try {
            ensureIndex();
            Map<String, Object> source = new HashMap<>();
            source.put(EsFieldConstant.ES_FIELD_TITLE, article.getTitle());
            source.put(EsFieldConstant.ES_FIELD_SHORT_TITLE, article.getShortTitle());
            source.put("summary", article.getSummary());
            source.put("user_id", article.getUserId());
            source.put("create_time", article.getCreateTime());

            IndexRequest request = new IndexRequest(EsIndexConstant.ES_INDEX_ARTICLE, TYPE, String.valueOf(article.getId()))
                    .source(source, XContentType.JSON);
            clientProvider.getObject().index(request, RequestOptions.DEFAULT);
        } catch (Exception e) {
            log.error("ES 索引文章失败, articleId={}", article.getId(), e);
        }
    }

    @Override
    public void deleteArticle(Long articleId) {
        if (!enabled() || articleId == null) {
            return;
        }
        try {
            DeleteRequest request = new DeleteRequest(EsIndexConstant.ES_INDEX_ARTICLE, TYPE, String.valueOf(articleId));
            clientProvider.getObject().delete(request, RequestOptions.DEFAULT);
        } catch (Exception e) {
            // 文档不存在时 ES 会返回 404，这里不视为业务失败
            log.warn("ES 删除文章索引失败, articleId={}", articleId, e);
        }
    }

    @Override
    public List<SimpleArticleDTO> searchSimple(String key, int limit) {
        if (!enabled()) {
            return null;
        }
        try {
            SearchSourceBuilder sourceBuilder = new SearchSourceBuilder();
            sourceBuilder.query(QueryBuilders.multiMatchQuery(key,
                    EsFieldConstant.ES_FIELD_TITLE,
                    EsFieldConstant.ES_FIELD_SHORT_TITLE));
            sourceBuilder.size(limit);
            sourceBuilder.fetchSource(new String[]{EsFieldConstant.ES_FIELD_TITLE,
                    EsFieldConstant.ES_FIELD_SHORT_TITLE}, null);

            SearchRequest request = new SearchRequest(new String[]{EsIndexConstant.ES_INDEX_ARTICLE}, sourceBuilder);
            SearchResponse response = clientProvider.getObject().search(request, RequestOptions.DEFAULT);
            List<SimpleArticleDTO> result = new ArrayList<>();
            for (SearchHit hit : response.getHits().getHits()) {
                Map<String, Object> source = hit.getSourceAsMap();
                SimpleArticleDTO dto = new SimpleArticleDTO();
                dto.setId(Long.valueOf(hit.getId()));
                dto.setTitle((String) source.get(EsFieldConstant.ES_FIELD_TITLE));
                result.add(dto);
            }
            return result;
        } catch (Exception e) {
            log.error("ES 搜索下拉框失败，将回退 SQL, key={}", key, e);
            return null;
        }
    }

    @Override
    public List<Long> searchIds(String key, PageParam page) {
        if (!enabled()) {
            return null;
        }
        try {
            SearchSourceBuilder sourceBuilder = new SearchSourceBuilder();
            sourceBuilder.query(QueryBuilders.multiMatchQuery(key,
                    EsFieldConstant.ES_FIELD_TITLE,
                    EsFieldConstant.ES_FIELD_SHORT_TITLE,
                    "summary"));
            int from = (int) Math.max(0, (page.getPageNum() - 1) * page.getPageSize());
            sourceBuilder.from(from).size((int) page.getPageSize());
            sourceBuilder.fetchSource(false);

            SearchRequest request = new SearchRequest(new String[]{EsIndexConstant.ES_INDEX_ARTICLE}, sourceBuilder);
            SearchResponse response = clientProvider.getObject().search(request, RequestOptions.DEFAULT);
            List<Long> ids = new ArrayList<>();
            for (SearchHit hit : response.getHits().getHits()) {
                ids.add(Long.valueOf(hit.getId()));
            }
            return ids;
        } catch (Exception e) {
            log.error("ES 文章搜索失败，将回退 SQL, key={}", key, e);
            return null;
        }
    }

    @Override
    public void rebuildIndex() {
        if (!enabled()) {
            return;
        }
        try {
            RestHighLevelClient client = clientProvider.getObject();
            GetIndexRequest getIndexRequest = new GetIndexRequest().indices(EsIndexConstant.ES_INDEX_ARTICLE);
            if (client.indices().exists(getIndexRequest, RequestOptions.DEFAULT)) {
                client.indices().delete(new DeleteIndexRequest(EsIndexConstant.ES_INDEX_ARTICLE), RequestOptions.DEFAULT);
            }
            ensureIndex();

            List<ArticleDO> articles = articleDao.lambdaQuery()
                    .eq(ArticleDO::getDeleted, YesOrNoEnum.NO.getCode())
                    .eq(ArticleDO::getStatus, PushStatusEnum.ONLINE.getCode())
                    .list();
            articles.forEach(this::indexArticle);
            log.info("ES 文章索引重建完成, size={}", articles.size());
        } catch (Exception e) {
            log.error("ES 文章索引重建失败", e);
        }
    }

    private void ensureIndex() throws Exception {
        RestHighLevelClient client = clientProvider.getObject();
        GetIndexRequest getIndexRequest = new GetIndexRequest().indices(EsIndexConstant.ES_INDEX_ARTICLE);
        if (client.indices().exists(getIndexRequest, RequestOptions.DEFAULT)) {
            return;
        }
        CreateIndexRequest createIndexRequest = new CreateIndexRequest(EsIndexConstant.ES_INDEX_ARTICLE);
        String mapping = "{\"properties\":{" +
                "\"title\":{\"type\":\"text\",\"analyzer\":\"standard\"}," +
                "\"short_title\":{\"type\":\"text\",\"analyzer\":\"standard\"}," +
                "\"summary\":{\"type\":\"text\",\"analyzer\":\"standard\"}," +
                "\"user_id\":{\"type\":\"long\"}," +
                "\"create_time\":{\"type\":\"date\"}" +
                "}}";
        createIndexRequest.mapping(TYPE, mapping, XContentType.JSON);
        client.indices().create(createIndexRequest, RequestOptions.DEFAULT);
    }
}
