package com.patient.io.service;

import com.patient.io.dto.BedTransferConfirmDTO;
import com.patient.io.dto.BedTransferDTO;
import com.patient.io.vo.BedTransferOptionsVO;
import com.patient.io.vo.BedTransferRecordVO;

import java.util.List;

public interface BedTransferService {

    /**
     * 获取调床/转科申请弹窗选项（当前床位、可选病区、目标病区床位及状态、原因选项）
     */
    BedTransferOptionsVO getTransferOptions(Long patientId, Long targetWardId);

    /**
     * 提交调床/转科申请（空床直接生效/预约生效；有在床患者或责任护士时进入待确认）
     */
    BedTransferRecordVO submitTransfer(BedTransferDTO dto);

    /**
     * 查询某病区待目标责任护士确认的转科/调床申请
     */
    List<BedTransferRecordVO> listPendingConfirm(Long wardId);

    /**
     * 目标责任护士/护士长确认接收转科申请（支持腾出原床或改派其他空床）
     */
    BedTransferRecordVO confirmTransfer(Long transferId, BedTransferConfirmDTO dto);

    /**
     * 查询患者调床/转科留痕记录
     */
    List<BedTransferRecordVO> listByPatient(Long patientId);

    /**
     * 定时任务调用：执行所有已到期的待生效调床申请
     */
    void executeDuePendingTransfers();
}
