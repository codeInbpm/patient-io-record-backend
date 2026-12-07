package com.patient.io.controller;

import com.patient.io.common.Result;
import com.patient.io.dto.NurseAssignDTO;
import com.patient.io.dto.PatientCreateDTO;
import com.patient.io.service.PatientService;
import com.patient.io.vo.DischargedPatientVO;
import com.patient.io.vo.PatientImportResultVO;
import com.patient.io.vo.PatientVO;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

@RestController
@RequestMapping("/v1/patients")
public class PatientController {

    @Autowired
    private PatientService patientService;

    /**
     * 护士长：创建病患档案
     */
    @PostMapping("/create")
    public Result<PatientVO> createPatient(@RequestBody @Validated PatientCreateDTO createDTO) {
        return Result.success(patientService.createPatient(createDTO));
    }

    /**
     * 护士长/管理员：编辑病患档案
     */
    @PutMapping("/update")
    public Result<PatientVO> updatePatient(@RequestBody @Validated com.patient.io.dto.PatientUpdateDTO updateDTO) {
        return Result.success(patientService.updatePatient(updateDTO));
    }

    /**
     * 护士长：为病人/床位分配专属责任护士
     */
    @PostMapping("/assign-nurse")
    public Result<Void> assignNurseToPatient(@RequestBody @Validated NurseAssignDTO assignDTO) {
        patientService.assignNurseToPatient(assignDTO);
        return Result.success();
    }

    /**
     * 获取病患列表（支持多维度查询：不做查询限制，护士可查看所有患者，亦可通过 myOnly=true 仅看我负责的）
     */
    @GetMapping("/list")
    public Result<List<PatientVO>> listPatients(
            @RequestParam(required = false) Long wardId,
            @RequestParam(required = false, defaultValue = "false") Boolean myOnly) {
        return Result.success(patientService.listPatientsForCurrentRole(wardId, myOnly));
    }

    @GetMapping("/{id}")
    public Result<PatientVO> getPatientDetail(@PathVariable Long id) {
        return Result.success(patientService.getPatientDetail(id));
    }

    @GetMapping("/my")
    public Result<PatientVO> getMyBoundPatient() {
        return Result.success(patientService.getMyBoundPatient());
    }

    /**
     * 护士长 / 当班责任护士：办理病人出院（释放床位并写入出区归档）
     */
    @PostMapping("/{id}/discharge")
    public Result<Void> dischargePatient(@PathVariable Long id) {
        patientService.dischargePatient(id);
        return Result.success();
    }

    /**
     * 查询病区出区列表（今出区=today / 全出区=month，含办理出院与跨病区转出留痕）
     */
    @GetMapping("/discharged")
    public Result<List<DischargedPatientVO>> listDischargedPatients(
            @RequestParam Long wardId,
            @RequestParam(defaultValue = "today") String range) {
        return Result.success(patientService.listDischargedPatients(wardId, range));
    }

    /**
     * 护士长/管理员：解绑患者微信
     */
    @PostMapping("/{id}/unbind-wechat")
    public Result<Void> unbindWechat(@PathVariable Long id) {
        patientService.unbindPatientWechat(id);
        return Result.success();
    }

    /**
     * 下载病患批量导入 Excel 模板 (.xlsx)
     */
    @GetMapping("/import-template")
    public void downloadImportTemplate(
            @RequestParam(required = false) Long wardId,
            HttpServletResponse response) throws IOException {
        byte[] bytes = patientService.buildImportTemplate(wardId);
        String filename = URLEncoder.encode("病患批量导入模板.xlsx", StandardCharsets.UTF_8.name())
                .replaceAll("\\+", "%20");
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setHeader("Content-Disposition", "attachment; filename*=UTF-8''" + filename);
        response.setContentLength(bytes.length);
        response.getOutputStream().write(bytes);
        response.getOutputStream().flush();
    }

    /**
     * 通过 Excel/CSV 模板批量导入病患档案
     */
    @PostMapping("/import")
    public Result<PatientImportResultVO> importPatients(
            @RequestParam("file") MultipartFile file,
            @RequestParam(required = false) Long defaultWardId) {
        return Result.success(patientService.importPatients(file, defaultWardId));
    }
}
