package com.energy.iot.bus;

import com.energy.common.exception.BusinessException;
import com.energy.common.observability.BusinessMetrics;
import com.energy.device.service.TelemetryService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class TelemetryBusConsumerTest {
    private final TelemetryService service = mock(TelemetryService.class);
    private final BusinessMetrics metrics = mock(BusinessMetrics.class);
    private final TelemetryBusConsumer consumer = new TelemetryBusConsumer(service, metrics);

    @Test
    void bufferFullPropagatesToTheContainerAndRedeliveryResumesAtTheRejectedFrame() {
        var record = record();
        doThrow(new BusinessException(507, "buffer full")).doNothing().when(service)
                .reportFromBroker(argThat(req -> req != null && "soc".equals(req.getMetric())), eq("kafka"));

        assertThrows(TelemetryBusConsumer.BufferFullException.class, () -> consumer.onTelemetry(record));
        var order = inOrder(service);
        order.verify(service).reportFromBroker(argThat(req -> "activePower".equals(req.getMetric())), eq("kafka"));
        order.verify(service).reportFromBroker(argThat(req -> "soc".equals(req.getMetric())), eq("kafka"));
        order.verifyNoMoreInteractions();

        consumer.onTelemetry(record);

        order.verify(service).reportFromBroker(argThat(req -> "soc".equals(req.getMetric())), eq("kafka"));
        order.verify(service).reportFromBroker(argThat(req -> "temperature".equals(req.getMetric())), eq("kafka"));
        order.verifyNoMoreInteractions();
        verifyNoInteractions(metrics);
    }

    @Test
    void permanentRejectionIsDeadLetteredAndLaterFramesProceed() {
        doThrow(new BusinessException(422, "invalid metric")).when(service)
                .reportFromBroker(argThat(req -> req != null && "soc".equals(req.getMetric())), eq("kafka"));

        consumer.onTelemetry(record());

        verify(metrics).telemetryBusDeadLettered();
        verify(service).reportFromBroker(argThat(req -> "temperature".equals(req.getMetric())), eq("kafka"));
    }

    private ConsumerRecord<String, String> record() {
        return new ConsumerRecord<>("telemetry", 0, 12, "meter", """
                [{"sn":"meter","metric":"activePower","value":15},
                 {"sn":"meter","metric":"soc","value":77},
                 {"sn":"meter","metric":"temperature","value":29}]
                """);
    }
}
