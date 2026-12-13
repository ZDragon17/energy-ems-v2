package com.energy.common.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Captures immutable MDC snapshots, including logs emitted by reused audit workers. */
public final class CapturedLogs extends AppenderBase<ILoggingEvent> implements AutoCloseable {
    private final Logger logger;
    private final Level previous;
    private final List<ILoggingEvent> events = new CopyOnWriteArrayList<>();

    public CapturedLogs(Class<?> source) {
        logger = (Logger) LoggerFactory.getLogger(source);
        previous = logger.getLevel();
        logger.setLevel(Level.DEBUG);
        start();
        logger.addAppender(this);
    }

    @Override protected void append(ILoggingEvent event) {
        event.prepareForDeferredProcessing();
        events.add(event);
    }

    public List<ILoggingEvent> events() { return List.copyOf(events); }

    public ILoggingEvent single(String text) {
        List<ILoggingEvent> matching = events.stream()
                .filter(e -> e.getFormattedMessage().contains(text)).toList();
        org.junit.jupiter.api.Assertions.assertEquals(1, matching.size(), () -> "Expected one " + text + ": " + events);
        return matching.getFirst();
    }

    @Override public void close() {
        logger.detachAppender(this);
        logger.setLevel(previous);
        stop();
    }
}
