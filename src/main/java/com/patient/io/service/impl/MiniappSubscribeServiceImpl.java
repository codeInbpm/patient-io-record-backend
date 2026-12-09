package com.patient.io.service.impl;

import cn.hutool.core.util.StrUtil;
import cn.hutool.http.HttpUtil;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.patient.io.common.BusinessException;
import com.patient.io.common.TenantContext;
import com.patient.io.common.UserContext;
import com.patient.io.dto.SubscribeReportDTO;
import com.patient.io.dto.SubscribeToggleDTO;
import com.patient.io.entity.Nurse;
import com.patient.io.entity.SysUser;
import com.patient.io.entity.UserSubscribeQuota;
import com.patient.io.mapper.NurseMapper;
import com.patient.io.mapper.SysUserMapper;
import com.patient.io.mapper.UserSubscribeQuotaMapper;
import com.patient.io.service.MiniappSubscribeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class MiniappSubscribeServiceImpl implements MiniappSubscribeService {

    private final UserSubscribeQuotaMapper quotaMapper;
    private final SysUserMapper sysUserMapper;
    private final NurseMapper nurseMapper;

    @Value("${wechat.miniapp.appid:}")
    private String appId;

    @Value("${wechat.miniapp.secret:}")
    private String appSecret;

    @Value("${wechat.miniapp.subscribe.infusion-template-id:}")
    private String infusionTemplateId;

    @Value("${wechat.miniapp.subscribe.schedule-template-id:}")
    private String scheduleTemplateId;

    @Value("${wechat.miniapp.subscribe.io-record-template-id:}")
    private String ioRecordTemplateId;

    @Value("${wechat.miniapp.subscribe.max-quota:30}")
    private int maxQuota;

    private volatile String cachedAccessToken = null;
    private volatile long tokenExpireTime = 0L;

    public synchronized String getAccessToken(boolean forceRefresh) {
        long now = System.currentTimeMillis();
        if (!forceRefresh && StrUtil.isNotBlank(cachedAccessToken) && now < tokenExpireTime) {
            return cachedAccessToken;
        }
        if (StrUtil.isBlank(appId) || StrUtil.isBlank(appSecret)) {
            log.warn("微信小程序 appid 或 secret 未配置，无法获取 access_token");
            return null;
        }
        String url = String.format(
                "https://api.weixin.qq.com/cgi-bin/token?grant_type=client_credential&appid=%s&secret=%s",
                appId.trim(), appSecret.trim());
        try {
            String respStr = HttpUtil.get(url, 5000);
            JSONObject json = JSON.parseObject(respStr);
            if (json != null && json.containsKey("access_token")) {
                cachedAccessToken = json.getString("access_token");
                int expiresIn = json.getIntValue("expires_in", 7200);
                tokenExpireTime = now + Math.max(expiresIn - 300, 60) * 1000L;
                return cachedAccessToken;
            }
            log.error("获取微信小程序 access_token 失败: {}", respStr);
        } catch (Exception e) {
            log.error("请求微信获取小程序 access_token 异常", e);
        }
        return null;
    }

    private List<TemplateMeta> allTemplates() {
        List<TemplateMeta> list = new ArrayList<>();
        if (StrUtil.isNotBlank(infusionTemplateId)) {
            list.add(new TemplateMeta(KEY_INFUSION, infusionTemplateId.trim(), "打针/换药/拔针提醒"));
        }
        if (StrUtil.isNotBlank(scheduleTemplateId)) {
            list.add(new TemplateMeta(KEY_SCHEDULE, scheduleTemplateId.trim(), "上班/交接班提醒"));
        }
        if (StrUtil.isNotBlank(ioRecordTemplateId)) {
            list.add(new TemplateMeta(KEY_IO_RECORD, ioRecordTemplateId.trim(), "出入量定时记录提醒"));
        }
        return list;
    }

    private String resolveTemplateId(String templateKey) {
        if (KEY_INFUSION.equals(templateKey)) return StrUtil.trimToNull(infusionTemplateId);
        if (KEY_SCHEDULE.equals(templateKey)) return StrUtil.trimToNull(scheduleTemplateId);
        if (KEY_IO_RECORD.equals(templateKey)) return StrUtil.trimToNull(ioRecordTemplateId);
        return null;
    }

    private String resolveTemplateKey(String templateId) {
        if (StrUtil.isBlank(templateId)) return null;
        String tid = templateId.trim();
        if (tid.equals(StrUtil.trimToEmpty(infusionTemplateId))) return KEY_INFUSION;
        if (tid.equals(StrUtil.trimToEmpty(scheduleTemplateId))) return KEY_SCHEDULE;
        if (tid.equals(StrUtil.trimToEmpty(ioRecordTemplateId))) return KEY_IO_RECORD;
        return null;
    }

    private SysUser requireCurrentMiniappUser() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "未登录");
        }
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null || StrUtil.isBlank(user.getOpenid())) {
            throw new BusinessException("仅支持小程序微信登录用户使用订阅提醒");
        }
        return user;
    }

    @Override
    public Map<String, Object> getMyStatus() {
        SysUser user = requireCurrentMiniappUser();
        List<UserSubscribeQuota> rows = quotaMapper.selectList(
                new LambdaQueryWrapper<UserSubscribeQuota>().eq(UserSubscribeQuota::getUserId, user.getId()));
        Map<String, UserSubscribeQuota> byKey = new HashMap<>();
        for (UserSubscribeQuota row : rows) {
            byKey.put(row.getTemplateKey(), row);
        }

        List<Map<String, Object>> items = new ArrayList<>();
        boolean needReplenish = false;
        int replenishThreshold = Math.max(maxQuota / 2, 10);

        for (TemplateMeta meta : allTemplates()) {
            UserSubscribeQuota q = byKey.get(meta.key);
            int remain = q != null && q.getRemainCount() != null ? q.getRemainCount() : 0;
            boolean alwaysAccept = q != null && Integer.valueOf(1).equals(q.getAlwaysAccept());
            boolean remindEnabled = q == null || !Integer.valueOf(0).equals(q.getRemindEnabled());
            if (remain < replenishThreshold) {
                needReplenish = true;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("templateKey", meta.key);
            item.put("templateId", meta.templateId);
            item.put("title", meta.title);
            item.put("remainCount", remain);
            item.put("alwaysAccept", alwaysAccept);
            item.put("remindEnabled", remindEnabled);
            items.add(item);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("maxQuota", maxQuota);
        result.put("needReplenish", needReplenish);
        result.put("items", items);
        return result;
    }

    @Override
    public Map<String, Object> reportSubscribe(SubscribeReportDTO dto) {
        SysUser user = requireCurrentMiniappUser();
        if (dto == null) {
            return getMyStatus();
        }
        Map<String, String> results = dto.getResults() != null ? dto.getResults() : Collections.emptyMap();
        Set<String> alwaysAcceptSet = dto.getAlwaysAcceptTemplates() != null
                ? new HashSet<>(dto.getAlwaysAcceptTemplates())
                : Collections.emptySet();

        Date now = new Date();
        for (TemplateMeta meta : allTemplates()) {
            String status = results.get(meta.templateId);
            boolean isAlways = alwaysAcceptSet.contains(meta.templateId);
            if (status == null && !isAlways) {
                continue;
            }

            UserSubscribeQuota quota = quotaMapper.selectOne(
                    new LambdaQueryWrapper<UserSubscribeQuota>()
                            .eq(UserSubscribeQuota::getUserId, user.getId())
                            .eq(UserSubscribeQuota::getTemplateId, meta.templateId));

            if (quota == null) {
                quota = new UserSubscribeQuota();
                quota.setUserId(user.getId());
                quota.setOpenid(user.getOpenid());
                quota.setTemplateKey(meta.key);
                quota.setTemplateId(meta.templateId);
                quota.setRemainCount("accept".equals(status) ? 1 : 0);
                quota.setAlwaysAccept(isAlways ? 1 : 0);
                quota.setRemindEnabled(1);
                if ("accept".equals(status)) {
                    quota.setLastReplenishTime(now);
                }
                quotaMapper.insert(quota);
            } else {
                quota.setOpenid(user.getOpenid());
                if ("accept".equals(status)) {
                    int current = quota.getRemainCount() != null ? quota.getRemainCount() : 0;
                    quota.setRemainCount(Math.min(current + 1, maxQuota));
                    quota.setLastReplenishTime(now);
                } else if ("reject".equals(status) || "ban".equals(status)) {
                    quota.setAlwaysAccept(0);
                }
                if (isAlways) {
                    quota.setAlwaysAccept(1);
                } else if (dto.getAlwaysAcceptTemplates() != null && !"accept".equals(status)) {
                    quota.setAlwaysAccept(0);
                }
                quotaMapper.updateById(quota);
            }
        }
        return getMyStatus();
    }

    @Override
    public void toggleRemind(SubscribeToggleDTO dto) {
        if (dto == null || StrUtil.isBlank(dto.getTemplateKey()) || dto.getEnabled() == null) {
            throw new BusinessException("参数不完整");
        }
        String templateId = resolveTemplateId(dto.getTemplateKey());
        if (StrUtil.isBlank(templateId)) {
            throw new BusinessException("未知的订阅模板类型");
        }
        SysUser user = requireCurrentMiniappUser();
        UserSubscribeQuota quota = quotaMapper.selectOne(
                new LambdaQueryWrapper<UserSubscribeQuota>()
                        .eq(UserSubscribeQuota::getUserId, user.getId())
                        .eq(UserSubscribeQuota::getTemplateId, templateId));
        int enabledVal = Boolean.TRUE.equals(dto.getEnabled()) ? 1 : 0;
        if (quota == null) {
            quota = new UserSubscribeQuota();
            quota.setUserId(user.getId());
            quota.setOpenid(user.getOpenid());
            quota.setTemplateKey(dto.getTemplateKey());
            quota.setTemplateId(templateId);
            quota.setRemainCount(0);
            quota.setAlwaysAccept(0);
            quota.setRemindEnabled(enabledVal);
            quotaMapper.insert(quota);
        } else {
            quota.setRemindEnabled(enabledVal);
            quotaMapper.updateById(quota);
        }
    }

    @Override
    public boolean sendToUser(Long sysUserId, String templateKey, Map<String, String> dataMap, String page) {
        if (sysUserId == null || StrUtil.isBlank(templateKey)) {
            return false;
        }
        String templateId = resolveTemplateId(templateKey);
        if (StrUtil.isBlank(templateId)) {
            return false;
        }

        UserSubscribeQuota quota = quotaMapper.selectOne(
                new LambdaQueryWrapper<UserSubscribeQuota>()
                        .eq(UserSubscribeQuota::getUserId, sysUserId)
                        .eq(UserSubscribeQuota::getTemplateId, templateId));
        if (quota == null || quota.getRemainCount() == null || quota.getRemainCount() <= 0) {
            return false;
        }
        if (Integer.valueOf(0).equals(quota.getRemindEnabled())) {
            return false;
        }
        if (StrUtil.isBlank(quota.getOpenid())) {
            return false;
        }

        JSONObject resJson = doSendRequest(quota.getOpenid(), templateId, dataMap, page, false);
        if (resJson == null) {
            return false;
        }
        int errcode = resJson.getIntValue("errcode", -1);
        if (errcode == 40001 || errcode == 42001) {
            resJson = doSendRequest(quota.getOpenid(), templateId, dataMap, page, true);
            if (resJson == null) {
                return false;
            }
            errcode = resJson.getIntValue("errcode", -1);
        }

        if (errcode == 0) {
            quota.setRemainCount(Math.max(quota.getRemainCount() - 1, 0));
            quota.setLastSendTime(new Date());
            quotaMapper.updateById(quota);
            log.info("小程序订阅消息发送成功 -> userId={}, key={}, remain={}", sysUserId, templateKey, quota.getRemainCount());
            return true;
        }

        if (errcode == 43101) {
            // 用户拒收或微信侧额度已耗尽，清零本地配额池并重置 alwaysAccept
            quota.setRemainCount(0);
            quota.setAlwaysAccept(0);
            quotaMapper.updateById(quota);
            log.warn("小程序订阅消息发送失败(43101 额度耗尽或拒收)，已清零配额 -> userId={}, key={}", sysUserId, templateKey);
        } else {
            log.error("小程序订阅消息发送失败 -> userId={}, key={}, resp={}", sysUserId, templateKey, resJson.toJSONString());
        }
        return false;
    }

    @Override
    public boolean sendToNurse(Long nurseId, String templateKey, Map<String, String> dataMap, String page) {
        if (nurseId == null) {
            return false;
        }
        boolean prevIgnore = TenantContext.isIgnoreTenant();
        Nurse nurse;
        try {
            TenantContext.setIgnoreTenant(true);
            nurse = nurseMapper.selectById(nurseId);
        } finally {
            TenantContext.setIgnoreTenant(prevIgnore);
        }
        if (nurse == null || nurse.getBoundUserId() == null) {
            return false;
        }
        return sendToUser(nurse.getBoundUserId(), templateKey, dataMap, page);
    }

    private JSONObject doSendRequest(String openid, String templateId, Map<String, String> dataMap, String page, boolean forceRefreshToken) {
        String token = getAccessToken(forceRefreshToken);
        if (StrUtil.isBlank(token)) {
            return null;
        }
        String url = "https://api.weixin.qq.com/cgi-bin/message/subscribe/send?access_token=" + token;
        JSONObject body = new JSONObject();
        body.put("touser", openid.trim());
        body.put("template_id", templateId);
        if (StrUtil.isNotBlank(page)) {
            body.put("page", page);
        }
        body.put("miniprogram_state", "formal");
        body.put("lang", "zh_CN");

        JSONObject data = new JSONObject();
        if (dataMap != null) {
            for (Map.Entry<String, String> entry : dataMap.entrySet()) {
                String key = entry.getKey();
                String val = entry.getValue() == null ? "" : entry.getValue().trim();
                if (key != null && key.startsWith("thing")) {
                    val = truncateThing(val);
                }
                JSONObject item = new JSONObject();
                item.put("value", val);
                data.put(key, item);
            }
        }
        body.put("data", data);

        try {
            String resp = HttpUtil.post(url, body.toJSONString(), 5000);
            return JSON.parseObject(resp);
        } catch (Exception e) {
            log.error("调用微信 subscribeMessage.send 异常, openid={}", openid, e);
            return null;
        }
    }

    /**
     * 微信订阅消息 thing 类型最多 20 个字符，超出直接报错 47003
     */
    private String truncateThing(String val) {
        if (StrUtil.isBlank(val)) {
            return "-";
        }
        return val.length() > 20 ? val.substring(0, 19) + "…" : val;
    }

    private static class TemplateMeta {
        final String key;
        final String templateId;
        final String title;

        TemplateMeta(String key, String templateId, String title) {
            this.key = key;
            this.templateId = templateId;
            this.title = title;
        }
    }
}
