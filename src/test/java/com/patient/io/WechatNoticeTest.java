package com.patient.io;

import cn.hutool.http.HttpUtil;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

public class WechatNoticeTest {

    @Test
    public void testSendWechatTemplateMessage() {
        String appId = "wxfa61288e111e915c";
        String appSecret = "71ea98149a9d75c8d6c11deb22f8d58b";
        String templateId = "CoRuom1t-nV2q84xTA-lsEECSPe9ZmC56gVUEtOAr-Q";
        String targetOpenid = "o5auo2CHf41SRsBnyBNxHF0LxV6A";

        // 1. 获取 access_token
        String tokenUrl = String.format("https://api.weixin.qq.com/cgi-bin/token?grant_type=client_credential&appid=%s&secret=%s",
                appId, appSecret);
        String tokenResp = HttpUtil.get(tokenUrl, 5000);
        System.out.println("获取 token 响应: " + tokenResp);
        JSONObject tokenJson = JSON.parseObject(tokenResp);
        String accessToken = tokenJson.getString("access_token");
        org.junit.jupiter.api.Assertions.assertNotNull(accessToken, "access_token 不应为空");

        // 2. 发送模板消息
        String sendUrl = "https://api.weixin.qq.com/cgi-bin/message/template/send?access_token=" + accessToken;

        JSONObject body = new JSONObject();
        body.put("touser", targetOpenid);
        body.put("template_id", templateId);

        JSONObject data = new JSONObject();
        data.put("title", createItem("【拔针预提醒 - 系统测试】", "#E6A23C"));
        data.put("bed", createItem("12床", "#173177"));
        data.put("name", createItem("xxsf", "#333333"));
        data.put("content", createItem("葡萄糖注射液 预计剩余 8 分钟滴完，请准备拔针", "#F56C6C"));
        data.put("time", createItem(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")), "#909399"));
        data.put("remark", createItem("测试消息发送成功！护士微信已成功连通。", "#67C23A"));

        body.put("data", data);

        String sendResult = HttpUtil.post(sendUrl, body.toJSONString(), 5000);
        System.out.println("发送模板消息响应: " + sendResult);

        JSONObject resJson = JSON.parseObject(sendResult);
        org.junit.jupiter.api.Assertions.assertEquals(0, resJson.getIntValue("errcode"), "微信返回 errcode 应为 0");
    }

    private JSONObject createItem(String value, String color) {
        JSONObject item = new JSONObject();
        item.put("value", value);
        item.put("color", color);
        return item;
    }
}
