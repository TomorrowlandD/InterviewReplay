package com.interviewreplay.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.interviewreplay.entity.InterviewSummary;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface InterviewSummaryMapper extends BaseMapper<InterviewSummary> {

    @Insert("""
            INSERT IGNORE INTO interview_summary (interview_id, status, manually_modified, summary_version)
            VALUES (#{interviewId}, 'NOT_GENERATED', 0, 0)
            """)
    int insertIgnoreDefault(@Param("interviewId") Long interviewId);

    @Select("SELECT id FROM interview_summary WHERE interview_id = #{interviewId} FOR UPDATE")
    Long lockRowByInterviewId(@Param("interviewId") Long interviewId);
}
