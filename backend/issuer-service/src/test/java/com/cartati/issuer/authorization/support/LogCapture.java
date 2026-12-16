package com.cartati.issuer.authorization.support;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;

/**
 * Collects the log events of the service, directly from Logback (not from the console).
 * Unlike OutputCaptureExtension, it does not depend on System.out nor on the order in which
 * the test classes run, so it gives the same result on every machine and in the CI.
 *
 * Use: start() in @BeforeEach, close() in @AfterEach, then read text().
 */
public final class LogCapture implements AutoCloseable {

    private final Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final Level levelBefore = root.getLevel();

    private LogCapture() {
    }

    public static LogCapture start() {
        LogCapture capture = new LogCapture();
        capture.appender.start();
        capture.root.addAppender(capture.appender);
        return capture;
    }

    /**
     * Same, but every logger also writes its DEBUG lines (Spring, Hibernate, ours) until close():
     * to prove that a secret is absent even from the most talkative logs.
     */
    public static LogCapture startWithDebug() {
        LogCapture capture = start();
        capture.root.setLevel(Level.DEBUG);
        return capture;
    }

    /**
     * Every captured line: the message, its transactionId as "txn=..." (from the MDC),
     * and the messages of an attached exception, so a PAN hidden there is found too.
     */
    public String text() {
        List<ILoggingEvent> events;
        synchronized (appender) {
            events = new ArrayList<>(appender.list);
        }
        return events.stream().map(LogCapture::line).collect(Collectors.joining("\n"));
    }

    @Override
    public void close() {
        root.setLevel(levelBefore);
        root.detachAppender(appender);
        appender.stop();
    }

    private static String line(ILoggingEvent event) {
        StringBuilder line = new StringBuilder()
                .append(event.getLevel()).append(' ')
                .append("txn=").append(event.getMDCPropertyMap().getOrDefault("transactionId", "")).append(' ')
                .append(event.getFormattedMessage());
        for (IThrowableProxy error = event.getThrowableProxy(); error != null; error = error.getCause()) {
            line.append(" | ").append(error.getClassName()).append(": ").append(error.getMessage());
        }
        return line.toString();
    }
}
