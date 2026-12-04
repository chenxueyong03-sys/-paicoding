package com.github.paicoding.forum.service.article.repository.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.github.paicoding.forum.service.article.repository.entity.ReadCountDO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 标签mapper接口
 *
 * @author XuYifei
 * @date 2024-07-12
 */
public interface ReadCountMapper extends BaseMapper<ReadCountDO> {

    /**
     * 批量累加阅读数。
     * <p>
     * 依赖 read_count 表上的唯一键 (document_id, document_type)，使用 upsert 保证并发安全，
     * 同时把多条增量合并成一条 SQL，降低批量回写时的数据库压力。
     */
    @Insert("<script>" +
            "INSERT INTO read_count(document_id, document_type, cnt, create_time, update_time) VALUES " +
            "<foreach collection='list' item='item' separator=','>" +
            "(#{item.documentId}, #{item.documentType}, #{item.cnt}, NOW(), NOW())" +
            "</foreach> " +
            "ON DUPLICATE KEY UPDATE cnt = cnt + VALUES(cnt), update_time = NOW()" +
            "</script>")
    int batchIncr(@Param("list") List<ReadCountDO> list);

    /**
     * 单条原子累加，作为兜底路径使用
     */
    @Insert("INSERT INTO read_count(document_id, document_type, cnt, create_time, update_time) " +
            "VALUES(#{documentId}, #{documentType}, #{cnt}, NOW(), NOW()) " +
            "ON DUPLICATE KEY UPDATE cnt = cnt + VALUES(cnt), update_time = NOW()")
    int incrBy(@Param("documentId") Long documentId,
               @Param("documentType") Integer documentType,
               @Param("cnt") Integer cnt);
}
