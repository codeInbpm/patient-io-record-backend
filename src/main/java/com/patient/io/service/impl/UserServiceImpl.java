package com.patient.io.service.impl;

import cn.hutool.http.HttpUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.patient.io.common.BusinessException;
import com.patient.io.common.UserContext;
import com.patient.io.config.JwtUtils;
import com.patient.io.dto.NurseBindDTO;
import com.patient.io.dto.PatientBindDTO;
import com.patient.io.dto.WxLoginDTO;
import com.patient.io.entity.*;
import com.patient.io.mapper.*;
import com.patient.io.service.UserService;
import com.patient.io.vo.LoginVO;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;

@Service
public class UserServiceImpl extends ServiceImpl<SysUserMapper, SysUser> implements UserService {

    @Value("${wechat.miniapp.appid:}")
    private String appId;

    @Value("${wechat.miniapp.secret:}")
    private String appSecret;

    @Autowired
    private JwtUtils jwtUtils;

    @Autowired
    private NurseMapper nurseMapper;

    @Autowired
    private PatientMapper patientMapper;

    @Autowired
    private WardMapper wardMapper;

    @Autowired
    private HospitalMapper hospitalMapper;

    @Autowired
    private DepartmentMapper departmentMapper;

    @Override
    public LoginVO wxLogin(WxLoginDTO loginDTO) {
        String openid = getOpenidByCode(loginDTO.getCode());
        if (!StringUtils.hasText(openid)) {
            throw new BusinessException("微信登录授权失败，无法获取OpenID");
        }

        LambdaQueryWrapper<SysUser> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SysUser::getOpenid, openid);
        SysUser user = getOne(wrapper);

        if (user == null) {
            user = new SysUser();
            user.setOpenid(openid);
            user.setNickname(StringUtils.hasText(loginDTO.getNickname()) ? loginDTO.getNickname() : "微信用户");
            user.setAvatarUrl(loginDTO.getAvatarUrl());
            user.setRole("NONE");
            user.setBindStatus(0);
            user.setStatus(1);
            save(user);
        } else {
            if (StringUtils.hasText(loginDTO.getNickname())) {
                user.setNickname(loginDTO.getNickname());
            }
            if (StringUtils.hasText(loginDTO.getAvatarUrl())) {
                user.setAvatarUrl(loginDTO.getAvatarUrl());
            }
            updateById(user);
        }

        return buildLoginVO(user);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LoginVO bindNurse(NurseBindDTO bindDTO) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "请先微信登录");
        }

        SysUser user = getById(userId);
        if (user == null) {
            throw new BusinessException("用户不存在");
        }

        boolean prevIgnore = com.patient.io.common.TenantContext.isIgnoreTenant();
        com.patient.io.common.TenantContext.setIgnoreTenant(true);
        try {
            // 校验医护工号（受控跨租户核验，结合所选医院精准定位）
            String jobNumber = bindDTO.getJobNumber().trim();
            LambdaQueryWrapper<Nurse> nWrapper = new LambdaQueryWrapper<>();
            nWrapper.eq(Nurse::getJobNumber, jobNumber)
                    .eq(Nurse::getStatus, 1);
            if (bindDTO.getHospitalId() != null) {
                nWrapper.eq(Nurse::getHospitalId, bindDTO.getHospitalId());
            }
            Nurse nurse = nurseMapper.selectOne(nWrapper);

            if (nurse == null) {
                throw new BusinessException("工号不存在、所属医院不匹配或该人员已离职，请核对工号");
            }

            if (nurse.getBoundUserId() != null && !nurse.getBoundUserId().equals(userId)) {
                throw new BusinessException("该工号已被其他微信绑定，不可重复绑定");
            }

            // 如果用户选择了医院和科室，做匹配或同步
            if (bindDTO.getHospitalId() != null) {
                if (nurse.getHospitalId() != null && !nurse.getHospitalId().equals(bindDTO.getHospitalId())) {
                    throw new BusinessException("所选医院与工号登记医院不一致");
                }
                if (nurse.getHospitalId() == null) {
                    Hospital h = hospitalMapper.selectById(bindDTO.getHospitalId());
                    if (h != null) {
                        nurse.setHospitalId(h.getId());
                        nurse.setHospitalName(h.getHospitalName());
                    }
                }
            }
            if (bindDTO.getDeptId() != null) {
                if (nurse.getDeptId() != null && !nurse.getDeptId().equals(bindDTO.getDeptId())) {
                    throw new BusinessException("所选科室与工号登记科室不一致");
                }
                if (nurse.getDeptId() == null) {
                    Department d = departmentMapper.selectById(bindDTO.getDeptId());
                    if (d != null) {
                        nurse.setDeptId(d.getId());
                        nurse.setDepartment(d.getDeptName());
                    }
                }
            }

            // 绑定更新（微信端角色统一归口为 HEAD_NURSE 或 NURSE，便于小程序端权限判断）
            nurse.setBoundUserId(userId);
            nurseMapper.updateById(nurse);

            String wxRole = "HEAD_NURSE".equals(nurse.getRole()) ? "HEAD_NURSE" : "NURSE";
            user.setRole(wxRole);
            user.setBindStatus(1);
            user.setBindRefId(nurse.getId());
            updateById(user);

            return buildLoginVO(user);
        } finally {
            com.patient.io.common.TenantContext.setIgnoreTenant(prevIgnore);
        }
    }

    /**
     * 校验患者输入的住院号（支持完整住院号或最后 4 位，忽略大小写与首尾空格；禁止少于 4 位防枚举）
     */
    static boolean matchesHospitalNo(String storedHospitalNo, String inputHospitalNo) {
        if (storedHospitalNo == null || inputHospitalNo == null) {
            return false;
        }
        String stored = storedHospitalNo.trim().toUpperCase();
        String input = inputHospitalNo.trim().toUpperCase();
        if (input.length() < 4 || stored.isEmpty()) {
            return false;
        }
        if (stored.equals(input)) {
            return true;
        }
        if (input.length() == 4 && stored.length() >= 4) {
            return stored.substring(stored.length() - 4).equals(input);
        }
        return false;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LoginVO bindPatient(PatientBindDTO bindDTO) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "请先微信登录");
        }

        SysUser user = getById(userId);
        if (user == null) {
            throw new BusinessException("用户不存在");
        }

        String inputHospitalNo = bindDTO.getHospitalNo() == null ? "" : bindDTO.getHospitalNo().trim();
        if (inputHospitalNo.length() < 4) {
            throw new BusinessException("请输入完整住院号或至少输入住院号后4位");
        }

        boolean prevIgnore = com.patient.io.common.TenantContext.isIgnoreTenant();
        com.patient.io.common.TenantContext.setIgnoreTenant(true);
        try {
            // T2-01 五要素强核验：医院 + 病区 + 床位 + 真实姓名 + 在院状态 + (完整住院号或后4位)
            LambdaQueryWrapper<Patient> pWrapper = new LambdaQueryWrapper<>();
            pWrapper.eq(Patient::getPatientName, bindDTO.getPatientName().trim())
                    .eq(Patient::getWardId, bindDTO.getWardId())
                    .eq(Patient::getStatus, 1);
            if (bindDTO.getHospitalId() != null) {
                pWrapper.eq(Patient::getHospitalId, bindDTO.getHospitalId());
            }
            List<Patient> candidates = patientMapper.selectList(pWrapper);

            String inputBedClean = bindDTO.getBedNo() == null ? "" : bindDTO.getBedNo().trim().replace("床", "");
            Patient patient = null;
            for (Patient c : candidates) {
                boolean bedMatched = (bindDTO.getBedId() != null && bindDTO.getBedId().equals(c.getBedId()))
                        || (c.getBedNo() != null && c.getBedNo().trim().replace("床", "").equals(inputBedClean));
                if (bedMatched && matchesHospitalNo(c.getHospitalNo(), inputHospitalNo)) {
                    patient = c;
                    break;
                }
            }

            if (patient == null) {
                throw new BusinessException("身份核验失败：姓名、医院/病区、床位号或住院号（完整号/后4位）不匹配，请核对腕带信息或联系责任护士");
            }

            if (patient.getBoundUserId() != null && !patient.getBoundUserId().equals(userId)) {
                throw new BusinessException("该病患档案已被其他微信账号绑定，如需换绑请联系责任护士");
            }

            patient.setBoundUserId(userId);
            patientMapper.updateById(patient);

            user.setRole("PATIENT");
            user.setBindStatus(1);
            user.setBindRefId(patient.getId());
            updateById(user);

            return buildLoginVO(user);
        } finally {
            com.patient.io.common.TenantContext.setIgnoreTenant(prevIgnore);
        }
    }

    @Override
    public LoginVO getCurrentUserInfo() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "请先登录");
        }
        SysUser user = getById(userId);
        if (user == null) {
            throw new BusinessException(404, "用户不存在");
        }
        return buildLoginVO(user);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void unbind() {
        Long userId = UserContext.getUserId();
        if (userId == null) return;
        SysUser user = getById(userId);
        if (user == null) return;

        if ("HEAD_NURSE".equals(user.getRole()) || "NURSE".equals(user.getRole())) {
            if (user.getBindRefId() != null) {
                nurseMapper.update(null, new LambdaUpdateWrapper<Nurse>()
                        .eq(Nurse::getId, user.getBindRefId())
                        .set(Nurse::getBoundUserId, null));
            }
        } else if ("PATIENT".equals(user.getRole())) {
            if (user.getBindRefId() != null) {
                patientMapper.update(null, new LambdaUpdateWrapper<Patient>()
                        .eq(Patient::getId, user.getBindRefId())
                        .set(Patient::getBoundUserId, null));
            }
        }

        update(null, new LambdaUpdateWrapper<SysUser>()
                .eq(SysUser::getId, userId)
                .set(SysUser::getRole, "NONE")
                .set(SysUser::getBindStatus, 0)
                .set(SysUser::getBindRefId, null));
    }

    @Override
    public List<Nurse> listActiveNurses() {
        LambdaQueryWrapper<Nurse> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Nurse::getStatus, 1)
                .orderByAsc(Nurse::getJobNumber);
        return nurseMapper.selectList(wrapper);
    }

    private LoginVO buildLoginVO(SysUser user) {
        String realName = null;
        String jobNumber = null;
        String department = null;
        Long hospitalId = null;
        String hospitalName = null;
        Long deptId = null;
        String building = null;
        Long wardId = null;
        String wardName = null;
        Long boundPatientId = null;
        String boundPatientName = null;
        String boundBedNo = null;

        boolean prevIgnore = com.patient.io.common.TenantContext.isIgnoreTenant();
        com.patient.io.common.TenantContext.setIgnoreTenant(true);
        try {
            if (user.getBindStatus() == 1 && user.getBindRefId() != null) {
                if ("HEAD_NURSE".equals(user.getRole()) || "NURSE".equals(user.getRole())) {
                    Nurse nurse = nurseMapper.selectById(user.getBindRefId());
                    if (nurse != null) {
                        realName = nurse.getRealName();
                        jobNumber = nurse.getJobNumber();
                        department = nurse.getDepartment();
                        hospitalId = nurse.getHospitalId();
                        hospitalName = nurse.getHospitalName();
                        deptId = nurse.getDeptId();
                        building = nurse.getBuilding() != null ? nurse.getBuilding() : nurse.getDepartment();
                        wardId = nurse.getWardId();
                        wardName = nurse.getWardName();
                    }
                } else if ("PATIENT".equals(user.getRole())) {
                    Patient patient = patientMapper.selectById(user.getBindRefId());
                    if (patient != null) {
                        boundPatientId = patient.getId();
                        boundPatientName = patient.getPatientName();
                        boundBedNo = patient.getBedNo();
                        realName = patient.getPatientName();
                        hospitalId = patient.getHospitalId();
                        Ward ward = wardMapper.selectById(patient.getWardId());
                        department = ward != null ? ward.getWardName() : "";
                        if (ward != null) {
                            if (ward.getHospitalId() != null) {
                                hospitalId = ward.getHospitalId();
                            }
                            hospitalName = ward.getHospitalName();
                            deptId = ward.getDeptId();
                            building = ward.getBuilding() != null ? ward.getBuilding() : ward.getDepartment();
                            wardId = ward.getId();
                            wardName = ward.getWardName();
                        }
                    }
                }
            }
        } finally {
            com.patient.io.common.TenantContext.setIgnoreTenant(prevIgnore);
        }

        // 先查出所属 hospitalId，再签发严格锁定租户的 JWT Token
        String token = jwtUtils.generateToken(user.getId(), user.getOpenid(), user.getRole(), hospitalId);

        return LoginVO.builder()
                .token(token)
                .userId(user.getId())
                .openid(user.getOpenid())
                .nickname(user.getNickname())
                .avatarUrl(user.getAvatarUrl())
                .role(user.getRole())
                .isBound(user.getBindStatus() == 1)
                .realName(realName)
                .jobNumber(jobNumber)
                .hospitalId(hospitalId)
                .hospitalName(hospitalName)
                .deptId(deptId)
                .department(department)
                .building(building)
                .wardId(wardId)
                .wardName(wardName)
                .boundPatientId(boundPatientId)
                .boundPatientName(boundPatientName)
                .boundBedNo(boundBedNo)
                .build();
    }

    private String getOpenidByCode(String code) {
        if (!StringUtils.hasText(appId) || !StringUtils.hasText(appSecret)) {
            throw new BusinessException("微信小程序AppID或Secret未配置");
        }
        try {
            String url = String.format("https://api.weixin.qq.com/sns/jscode2session?appid=%s&secret=%s&js_code=%s&grant_type=authorization_code",
                    appId.trim(), appSecret.trim(), code.trim());
            String response = HttpUtil.get(url, 5000);
            JSONObject json = JSONUtil.parseObj(response);
            if (json.containsKey("errcode") && json.getInt("errcode") != 0) {
                // 如果是开发工具测试号或者非法code，给明确提示
                throw new BusinessException("微信换取OpenID失败：" + json.getStr("errmsg"));
            }
            return json.getStr("openid");
        } catch (BusinessException be) {
            throw be;
        } catch (Exception e) {
            throw new BusinessException("连接微信登录接口失败: " + e.getMessage());
        }
    }
}
