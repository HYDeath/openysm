package com.elfmcys.yesstevemodel.fabric.client;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.filter.AbstractFilter;

/**
 * ETF can emit "stack has popped early" once per entity feature per frame.
 * That path wrote tens of millions of lines into latest.log and stalled the render thread.
 */
public final class EtfStackLogFilter extends AbstractFilter {
    private static final String MARKER = "ETFState stack has popped early";
    private long windowStart;
    private int count;

    private EtfStackLogFilter() {
        super(Filter.Result.DENY, Filter.Result.NEUTRAL);
    }

    public static void install() {
        try {
            LoggerContext context = (LoggerContext) LogManager.getContext(false);
            Configuration configuration = context.getConfiguration();
            configuration.getRootLogger().addFilter(new EtfStackLogFilter());
            context.updateLoggers();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public Result filter(LogEvent event) {
        if (event.getLevel().isMoreSpecificThan(Level.WARN) || event.getLevel() == Level.ERROR) {
            String message = event.getMessage().getFormattedMessage();
            if (message != null && message.contains(MARKER)) {
                return allowBurst(event.getTimeMillis());
            }
        }
        return Result.NEUTRAL;
    }

    private synchronized Result allowBurst(long now) {
        if (now - windowStart >= 1000L) {
            windowStart = now;
            count = 0;
        }
        count++;
        return count <= 8 ? Result.NEUTRAL : Result.DENY;
    }
}
