package com.patient.io.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.util.Date;

/**
 * 小程序用户一次性订阅消息配额池（静默蓄水）
 */
@Data
@TableName("user_subscribe_quota")
public class UserSubscribeQuota implements Serializable {
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;
    private String openid;
    private String templateKey;
    private String templateId;
    private Integer remainCount;
    private Integer alwaysAccept;
    private Integer remindEnabled;
    private Date lastReplenishTime;
    private Date lastSendTime;
    private Date createTime;
    private Date updateTime;
}
