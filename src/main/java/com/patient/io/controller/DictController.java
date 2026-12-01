package com.patient.io.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.patient.io.common.Result;
import com.patient.io.common.TenantContext;
import com.patient.io.entity.Bed;
import com.patient.io.entity.Department;
import com.patient.io.entity.Hospital;
import com.patient.io.entity.Ward;
import com.patient.io.mapper.BedMapper;
import com.patient.io.mapper.DepartmentMapper;
import com.patient.io.mapper.HospitalMapper;
import com.patient.io.mapper.WardMapper;
import com.patient.io.service.DictService;
import com.patient.io.vo.DictItemVO;
import com.patient.io.vo.HospitalTreeVO;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/v1/dict")
public class DictController {

    @Autowired
    private HospitalMapper hospitalMapper;

    @Autowired
    private DepartmentMapper departmentMapper;

    @Autowired
    private WardMapper wardMapper;

    @Autowired
    private BedMapper bedMapper;

    @Autowired
    private DictService dictService;

    /**
     * 批量取业务字典（下拉选项），多个编码逗号分隔。
     * 例：GET /v1/dict/batch?codes=nursing_level,patient_type
     */
    @GetMapping("/batch")
    public Result<Map<String, List<DictItemVO>>> batch(@RequestParam("codes") String codes,
                                                      @RequestParam(value = "hospitalId", required = false) Long hospitalId) {
        List<String> codeList = Arrays.stream(codes.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .distinct()
                .collect(Collectors.toList());
        return Result.success(dictService.batchItems(resolveHospital(hospitalId), codeList));
    }

    /**
     * 单个字典的启用项
     */
    @GetMapping("/items")
    public Result<List<DictItemVO>> items(@RequestParam("code") String code,
                                         @RequestParam(value = "hospitalId", required = false) Long hospitalId) {
        List<DictItemVO> vos = dictService.batchItems(resolveHospital(hospitalId), java.util.Collections.singletonList(code))
                .getOrDefault(code, new ArrayList<>());
        return Result.success(vos);
    }

    /**
     * 显式入参 > 当前登录租户 > 平台通用
     */
    private Long resolveHospital(Long hospitalId) {
        if (hospitalId != null) {
            return hospitalId;
        }
        return TenantContext.getHospitalId();
    }

    /**
     * 获取医院及科室级联列表（供护士长/护士、患者绑定时使用，仅返回基础架构名称，无任何患者隐私）
     */
    @GetMapping("/hospitals")
    public Result<List<HospitalTreeVO>> listHospitals() {
        boolean prev = TenantContext.isIgnoreTenant();
        TenantContext.setIgnoreTenant(true);
        try {
            LambdaQueryWrapper<Hospital> hWrapper = new LambdaQueryWrapper<>();
            hWrapper.eq(Hospital::getStatus, 1).orderByAsc(Hospital::getSortOrder);
            List<Hospital> hospitals = hospitalMapper.selectList(hWrapper);

            LambdaQueryWrapper<Department> dWrapper = new LambdaQueryWrapper<>();
            dWrapper.eq(Department::getStatus, 1).orderByAsc(Department::getSortOrder);
            List<Department> departments = departmentMapper.selectList(dWrapper);

            Map<Long, List<Department>> deptMap = departments.stream()
                    .collect(Collectors.groupingBy(Department::getHospitalId));

            List<HospitalTreeVO> result = new ArrayList<>();
            for (Hospital h : hospitals) {
                List<Department> dList = deptMap.getOrDefault(h.getId(), new ArrayList<>());
                List<HospitalTreeVO.DepartmentVO> dVos = dList.stream().map(d ->
                        HospitalTreeVO.DepartmentVO.builder()
                                .id(d.getId())
                                .hospitalId(d.getHospitalId())
                                .deptName(d.getDeptName())
                                .deptCode(d.getDeptCode())
                                .build()
                ).collect(Collectors.toList());

                result.add(HospitalTreeVO.builder()
                        .id(h.getId())
                        .hospitalName(h.getHospitalName())
                        .hospitalCode(h.getHospitalCode())
                        .departments(dVos)
                        .build());
            }
            return Result.success(result);
        } finally {
            TenantContext.setIgnoreTenant(prev);
        }
    }

    /**
     * 按医院ID获取科室列表
     */
    @GetMapping("/departments")
    public Result<List<Department>> listDepartments(@RequestParam(value = "hospitalId", required = false) Long hospitalId) {
        boolean prev = TenantContext.isIgnoreTenant();
        TenantContext.setIgnoreTenant(true);
        try {
            LambdaQueryWrapper<Department> wrapper = new LambdaQueryWrapper<>();
            wrapper.eq(Department::getStatus, 1);
            if (hospitalId != null) {
                wrapper.eq(Department::getHospitalId, hospitalId);
            }
            wrapper.orderByAsc(Department::getSortOrder);
            return Result.success(departmentMapper.selectList(wrapper));
        } finally {
            TenantContext.setIgnoreTenant(prev);
        }
    }

    /**
     * T2-01 脱敏公开接口：按医院ID获取启用病区列表（仅返回 id/wardName/building/department，不含任何患者隐私）
     */
    @GetMapping("/public-wards")
    public Result<List<Map<String, Object>>> listPublicWards(@RequestParam("hospitalId") Long hospitalId) {
        boolean prev = TenantContext.isIgnoreTenant();
        TenantContext.setIgnoreTenant(true);
        try {
            List<Ward> wards = wardMapper.selectList(new LambdaQueryWrapper<Ward>()
                    .select(Ward::getId, Ward::getHospitalId, Ward::getWardName, Ward::getBuilding, Ward::getDepartment)
                    .eq(Ward::getHospitalId, hospitalId)
                    .eq(Ward::getStatus, 1)
                    .orderByAsc(Ward::getSortOrder)
                    .orderByAsc(Ward::getId));
            List<Map<String, Object>> result = new ArrayList<>();
            for (Ward w : wards) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", w.getId());
                row.put("hospitalId", w.getHospitalId());
                row.put("wardName", w.getWardName());
                row.put("building", w.getBuilding());
                row.put("department", w.getDepartment());
                result.add(row);
            }
            return Result.success(result);
        } finally {
            TenantContext.setIgnoreTenant(prev);
        }
    }

    /**
     * T2-01 脱敏公开接口：按病区ID获取床位号列表（严禁返回在院患者姓名、住院号、出入量等任何隐私字段）
     */
    @GetMapping("/public-beds")
    public Result<List<Map<String, Object>>> listPublicBeds(@RequestParam("wardId") Long wardId) {
        boolean prev = TenantContext.isIgnoreTenant();
        TenantContext.setIgnoreTenant(true);
        try {
            List<Bed> beds = bedMapper.selectList(new LambdaQueryWrapper<Bed>()
                    .select(Bed::getId, Bed::getWardId, Bed::getRoomNo, Bed::getBedNo)
                    .eq(Bed::getWardId, wardId)
                    .orderByAsc(Bed::getSortOrder)
                    .orderByAsc(Bed::getId));
            List<Map<String, Object>> result = new ArrayList<>();
            for (Bed b : beds) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", b.getId());
                row.put("wardId", b.getWardId());
                row.put("roomNo", b.getRoomNo());
                row.put("bedNo", b.getBedNo());
                result.add(row);
            }
            return Result.success(result);
        } finally {
            TenantContext.setIgnoreTenant(prev);
        }
    }
}
