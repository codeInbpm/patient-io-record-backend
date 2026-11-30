package com.patient.io;

import com.patient.io.dto.InfusionCreateDTO;
import com.patient.io.dto.InfusionEndDTO;
import com.patient.io.dto.SpecialHandoverSaveDTO;
import com.patient.io.service.InfusionService;
import com.patient.io.service.ShiftHandoverSpecialService;
import com.patient.io.vo.InfusionVO;
import com.patient.io.vo.SpecialHandoverVO;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
public class InfusionAndHandoverIntegrationTest {

    @Autowired
    private InfusionService infusionService;

    @Autowired
    private ShiftHandoverSpecialService handoverSpecialService;

    @Test
    public void testFullWorkflow() {
        // 1. 测试登记补液
        InfusionCreateDTO createDTO = new InfusionCreateDTO();
        createDTO.setPatientId(1L); // 李建国，病区 ward_id = 3
        createDTO.setCapacity(250);
        createDTO.setUsageType("ivg");
        createDTO.setStartTime(LocalDateTime.now().minusMinutes(30));
        createDTO.setEstimatedEndTime(LocalDateTime.now().plusMinutes(60));
        createDTO.setRemark("抗生素抗感染治疗");
        createDTO.setSyncToIntake(true);
        createDTO.setImageUrls(Collections.singletonList("http://139.224.27.132:9000/patient-io-record/infusion/test.jpg"));

        Long infusionId = infusionService.createInfusion(createDTO);
        assertNotNull(infusionId, "补液记录ID应生成成功");

        com.patient.io.vo.InfusionVO detail = infusionService.getInfusionDetail(infusionId);
        assertNotNull(detail);
        System.out.println("补液生成成功，patientId=" + detail.getPatientId() + ", wardId=" + detail.getWardId() + ", status=" + detail.getStatus());

        // 2. 验证正在补液列表
        List<InfusionVO> activeList = infusionService.listActiveInfusions(detail.getWardId());
        assertTrue(activeList.stream().anyMatch(v -> v.getId().equals(infusionId)), "正在补液列表应包含刚创建的记录");

        Long wardId = detail.getWardId();

        // 3. 测试自动生成特殊交接班草稿
        SpecialHandoverVO draftVO = handoverSpecialService.getSpecialHandover(wardId, LocalDate.now(), "ALL_DAY");
        assertNotNull(draftVO, "特殊交接班草稿不应为空");
        System.out.println("特殊交接班自动预填结果: " + draftVO.getPipeLevel1Json());

        // 4. 保存交接班表
        SpecialHandoverSaveDTO saveDTO = new SpecialHandoverSaveDTO();
        saveDTO.setWardId(wardId);
        saveDTO.setHandoverDate(LocalDate.now());
        saveDTO.setShiftType("ALL_DAY");
        saveDTO.setPipeLevel1Json(draftVO.getPipeLevel1Json());
        saveDTO.setPipeCatheterJson(draftVO.getPipeCatheterJson());
        saveDTO.setPipeIvgJson(draftVO.getPipeIvgJson());
        saveDTO.setSpecialCases("01床夜间心率平稳，补液正常滴注中");
        saveDTO.setStatus("SUBMITTED");

        Long handoverId = handoverSpecialService.saveSpecialHandover(saveDTO);
        assertNotNull(handoverId, "交接班保存应返回ID");

        // 5. 测试结束拔针
        InfusionEndDTO endDTO = new InfusionEndDTO();
        endDTO.setInfusionId(infusionId);
        endDTO.setActualEndTime(LocalDateTime.now());
        endDTO.setActualIntakeAmount(250);
        endDTO.setStatus("COMPLETED");
        endDTO.setRemark("顺利滴毕拔针");
        infusionService.endInfusion(endDTO);

        // 验证已从正在补液列表移除
        List<InfusionVO> activeListAfter = infusionService.listActiveInfusions(wardId);
        assertFalse(activeListAfter.stream().anyMatch(v -> v.getId().equals(infusionId)), "拔针后应不再出现在正在补液列表中");

        // 验证已加入已结束补液列表
        List<InfusionVO> completedList = infusionService.listCompletedInfusions(wardId, LocalDate.now());
        assertTrue(completedList.stream().anyMatch(v -> v.getId().equals(infusionId)), "已结束列表应包含刚拔针的补液记录");

        System.out.println(">>> 补液管理与特殊交接班集成业务测试全部通过！");
    }
}
