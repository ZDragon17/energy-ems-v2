package com.energy.device.service;

import com.energy.common.exception.BusinessException;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.device.mapper.ProductTemplateMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ProductTemplateService#delete} 单元测试：
 * 删除前校验 device_instance 引用，有引用拒绝并给出设备数，无引用正常逻辑删除。
 */
@ExtendWith(MockitoExtension.class)
class ProductTemplateServiceTest {

    @Mock
    private ProductTemplateMapper productTemplateMapper;

    @Mock
    private DeviceInstanceMapper deviceInstanceMapper;

    @InjectMocks
    private ProductTemplateService productTemplateService;

    @Test
    @DisplayName("仍有 2 台设备引用 → 拒绝删除并提示设备数")
    void should_rejectDelete_when_referencedByDevices() {
        when(deviceInstanceMapper.selectCount(any())).thenReturn(2L);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> productTemplateService.delete(7L));

        assertEquals("该产品模板已有 2 台设备使用，不可删除", ex.getMessage());
        verify(productTemplateMapper, never()).deleteById(any(Long.class));
    }

    @Test
    @DisplayName("无设备引用 → 正常逻辑删除")
    void should_delete_when_noDeviceReference() {
        when(deviceInstanceMapper.selectCount(any())).thenReturn(0L);

        productTemplateService.delete(7L);

        verify(productTemplateMapper).deleteById(7L);
    }
}
