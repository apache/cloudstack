// Licensed to the Apache Software Foundation (ASF) under one
// or more contributor license agreements.  See the NOTICE file
// distributed with this work for additional information
// regarding copyright ownership.  The ASF licenses this file
// to you under the Apache License, Version 2.0 (the
// "License"); you may not use this file except in compliance
// with the License.  You may obtain a copy of the License at
//
//   http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing,
// software distributed under the License is distributed on an
// "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
// KIND, either express or implied.  See the License for the
// specific language governing permissions and limitations
// under the License.
package com.cloud.agent;

import com.cloud.agent.api.AgentConnectStatusAnswer;
import com.cloud.agent.api.AgentConnectStatusCommand;
import com.cloud.agent.api.Answer;
import com.cloud.agent.api.Command;
import com.cloud.agent.api.StartupAnswer;
import com.cloud.agent.api.StartupCommand;
import com.cloud.agent.properties.AgentProperties;
import com.cloud.agent.properties.AgentPropertiesFileHandler;
import com.cloud.agent.transport.Request;
import com.cloud.exception.CloudException;
import com.cloud.exception.OperationTimedoutException;
import com.cloud.host.Status;
import com.cloud.resource.ResourceStatusUpdater;
import com.cloud.resource.ServerResource;
import com.cloud.utils.concurrency.NamedThreadFactory;
import com.cloud.utils.nio.Link;
import org.apache.cloudstack.threadcontext.ThreadContextCommandUtil;
import org.apache.cloudstack.threadcontext.ThreadContextUtil;
import org.apache.commons.lang3.ArrayUtils;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.LogManager;

import java.io.IOException;
import java.nio.channels.ClosedChannelException;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

public class HostConnectProcess {
    private static final Logger logger = LogManager.getLogger(HostConnectProcess.class);

    public static final int DEFAULT_ASYNC_COMMAND_TIMEOUT_SEC = positiveOrDefault(
            AgentPropertiesFileHandler.getPropertyValue(AgentProperties.ASYNC_COMMAND_TIMEOUT_SEC), AgentProperties.ASYNC_COMMAND_TIMEOUT_SEC);

    public static final int DEFAULT_ASYNC_STARTUP_COMMAND_TIMEOUT_SEC = positiveOrDefault(
            AgentPropertiesFileHandler.getPropertyValue(AgentProperties.ASYNC_STARTUP_COMMAND_TIMEOUT_SEC), AgentProperties.ASYNC_STARTUP_COMMAND_TIMEOUT_SEC);

    static final long HOST_STATUS_CHECK_INITIAL_DELAY_SEC = 10;
    private long hostStatusCheckDelaySec = sanitizeHostStatusCheckDelay(AgentPropertiesFileHandler.getPropertyValue(AgentProperties.AGENT_HOST_STATUS_CHECK_DELAY_SEC));
    private final AtomicReference<ScheduledFuture<?>> hostStatusFutureRef = new AtomicReference<>();
    private final Agent agent;
    private ScheduledExecutorService hostStatusExecutor;

    public HostConnectProcess(Agent agent) {
        this.agent = agent;
        initExecutors();
    }

    private void initExecutors() {
        stop();
        var threadFactory = new NamedThreadFactory("Agent-" + HostStatusTask.class.getSimpleName());
        hostStatusExecutor = Executors.newScheduledThreadPool(1, threadFactory);
    }

    /**
     * Stops the whole connect process and cancels all scheduled asynchronous tasks.
     * Returns {@link Boolean#TRUE} if {@link HostConnectProcess} was waiting for {@link StartupAnswer}.
     */
    public synchronized boolean stop() {
        logger.debug("Stopping connect process. The process is active: {}", isInProgress());
        stopHostStatusExecutor();
        logger.debug("Stopped executor");
        Optional<? extends ScheduledFuture<?>> hostStatusOpt = Optional.ofNullable(hostStatusFutureRef.getAndSet(null))
                .filter(Predicate.not(ScheduledFuture::isCancelled));

        hostStatusOpt.ifPresent(future -> future.cancel(true));
        logger.debug("Cancelled future");

        return hostStatusOpt.isPresent();
    }

    private void stopHostStatusExecutor() {
        if (hostStatusExecutor != null) {
            hostStatusExecutor.shutdownNow();
            hostStatusExecutor = null;
        }
    }

    public synchronized void scheduleConnectProcess(Link link, boolean connectionTransfer) {
        logger.debug("Scheduling connect process for {}", link);
        initExecutors();

        var task = new HostStatusTask(link, connectionTransfer, agent);
        var future = hostStatusExecutor.scheduleWithFixedDelay(ThreadContextUtil.wrapThreadContext(task),
                HOST_STATUS_CHECK_INITIAL_DELAY_SEC,
                hostStatusCheckDelaySec, TimeUnit.SECONDS);
        task.setFuture(future);
        hostStatusFutureRef.set(future);
    }

    /**
     * Returns {@link Boolean#TRUE} if {@link HostStatusTask} created and scheduled.
     * That means there is already {@link Status#Connecting} process is running.
     */
    public boolean isInProgress() {
        return Optional.ofNullable(hostStatusFutureRef.get())
                .filter(Predicate.not(ScheduledFuture::isCancelled)).isPresent();
    }

    public boolean updateHostStatusCheckDelay(int newDelaySec) {
        if (newDelaySec <= 0) {
            logger.warn("Ignoring host status check delay of {} seconds, it must be positive; keeping {} seconds", newDelaySec, hostStatusCheckDelaySec);
            return false;
        }
        logger.info("Updating host status check delay from {} to {} seconds", hostStatusCheckDelaySec, newDelaySec);
        this.hostStatusCheckDelaySec = newDelaySec;
        return true;
    }

    long getHostStatusCheckDelaySec() {
        return hostStatusCheckDelaySec;
    }

    // a non-positive timeout would make the synchronous wait unbounded
    static int positiveOrDefault(Integer value, AgentProperties.Property<Integer> property) {
        if (value != null && value > 0) {
            return value;
        }
        logger.warn("Ignoring {}={}, it must be positive; using {}", property.getName(), value, property.getDefaultValue());
        return property.getDefaultValue();
    }

    static long sanitizeHostStatusCheckDelay(long delaySec) {
        if (delaySec > 0) {
            return delaySec;
        }
        int defaultDelaySec = AgentProperties.AGENT_HOST_STATUS_CHECK_DELAY_SEC.getDefaultValue();
        logger.warn("Ignoring configured host status check delay of {} seconds, it must be positive; using {} seconds", delaySec, defaultDelaySec);
        return defaultDelaySec;
    }

    /**
     * Task waits for the Host to be available to connect to submit {@link StartupCommand}.
     * Checks Host status on Management Server cluster and submit {@link StartupCommand} only if there is no lock and
     * Host is not {@link Status#Connecting}.
     */
    public static class HostStatusTask implements Runnable, AsyncSend {
        private final Link link;
        private final boolean forceConnect;
        private final Agent agent;
        // each task generation cancels only its own schedule, never a newer connect process
        private final AtomicReference<ScheduledFuture<?>> ownFutureRef = new AtomicReference<>();

        public HostStatusTask(Link link, boolean forceConnect, Agent agent) {
            logger.debug("{} created", this.getClass().getSimpleName());
            this.link = link;
            this.forceConnect = forceConnect;
            this.agent = agent;
        }

        public void setFuture(ScheduledFuture<?> future) {
            ownFutureRef.set(future);
        }

        private void cancel() {
            logger.debug("Cancelling future");
            Optional.ofNullable(ownFutureRef.get())
                    .filter(Predicate.not(ScheduledFuture::isCancelled))
                    .ifPresent(future -> future.cancel(true));
            logger.debug("Cancelled future");
        }

        @Override
        public void run() {
            try {
                logger.debug("Running {}", getClass().getSimpleName());
                runInternal();
            } catch (Exception e) {
                if (stopped()) {
                    logger.debug("{} was stopped", getClass().getSimpleName());
                    return;
                }
                logger.error("Failed to run {}", getClass().getSimpleName(), e);
            }
        }

        private static boolean stopped() {
            return Thread.currentThread().isInterrupted();
        }

        private void runInternal() {
            ServerAttache attache = (ServerAttache) link.attachment();
            if (attache == null || attache.getLink() == null) {
                cancel();
                return;
            }

            AgentConnectStatusAnswer answer;
            try {
                answer = getAgentConnectStatusAnswer(attache);
            } catch (IOException e) {
                if (stopped()) {
                    return;
                }
                cancel();
                logger.error("The connection to {} interrupted, restarting the whole process", link, e);
                agent.getRequestHandler().submit(() -> agent.reconnect(link, null, forceConnect));
                return;
            }
            if (answer == null) {
                logger.warn("Received empty agent connect status answer, will retry later");
                return;
            }
            Boolean lockAvailable = answer.isLockAvailable();
            Status status = answer.getHostStatus();
            if (Boolean.TRUE.equals(lockAvailable)) {
                // send startup command here
                logger.info("There is no lock and Host status is {}", status);
                try {
                    // the agent stops this process when it processes the startup answer
                    sendStartupCommand();
                    logger.debug("Sending startup command to {} finished", link);
                } catch (RuntimeException e) {
                    if (stopped()) {
                        return;
                    }
                    logger.error("Failed to send startup command to {}", link, e);
                } catch (IOException e) {
                    if (stopped()) {
                        return;
                    }
                    cancel();
                    logger.error("The connection to {} interrupted, restarting the whole process", link, e);
                    agent.getRequestHandler().submit(() -> agent.reconnect(link, null, forceConnect));
                }
            } else {
                logger.info("There is lock and Host status is {}, will retry later", status);
            }
        }

        private AgentConnectStatusAnswer getAgentConnectStatusAnswer(ServerAttache attache) throws IOException {
            AgentConnectStatusCommand command = agent.setupAgentConnectStatusCommand(new AgentConnectStatusCommand());
            var commands = new Command[]{command};
            try {
                return send(attache, commands, AgentConnectStatusAnswer.class, DEFAULT_ASYNC_COMMAND_TIMEOUT_SEC);
            } catch (RuntimeException e) {
                String commandName = commands[0].getClass().getSimpleName();
                logger.error("Failed to retrieve {}, will retry later", commandName, e);
                return null;
            }
        }

        public void sendStartupCommand() throws IOException {
            ServerAttache attache = (ServerAttache) link.attachment();
            if (attache == null || attache.getLink() == null) {
                return;
            }
            ServerResource serverResource = agent.getResource();
            StartupCommand[] startup = serverResource.initialize();
            if (ArrayUtils.isEmpty(startup)) {
                logger.warn("No startup commands returned from {}, Startup command sending skipped", serverResource.getName());
                return;
            }
            String msHostList = agent.getPersistentProperty("host");
            // need to downcast StartupCommand[] to Command[], otherwise logger will fail to decode JSON on MS side
            Command[] commands = new Command[startup.length];
            for (int i = 0; i < startup.length; i++) {
                StartupCommand command = startup[i];
                commands[i] = command;
                agent.setupStartupCommand(command);
                command.setMSHostList(msHostList);
                command.setConnectionTransferred(forceConnect);
                ThreadContextCommandUtil.setContextInCommand(command);
            }
            String commandName = commands[0].getClass().getSimpleName();
            boolean needAdditionalValidation = false;
            try {
                logger.debug("Sending command {} to {}", commandName, link);
                var answer = send(attache, commands, StartupAnswer.class, DEFAULT_ASYNC_STARTUP_COMMAND_TIMEOUT_SEC);
                logger.info("Received answer for {} from {}: {}, cancelling", commandName, link, answer);
            } catch (RuntimeException e) {
                if (stopped()) {
                    logger.debug("Connect process was stopped while sending {} to {}", commandName, link);
                    return;
                }
                Throwable cause = e.getCause();
                if (cause instanceof OperationTimedoutException) {
                    String msg = String.format("Failed to retrieve answer for the command %s, sent to %s",
                            commandName, link);
                    logger.error(msg, e);
                    needAdditionalValidation = true;
                } else {
                    String msg = String.format("Failed to send command %s to %s", commandName, link);
                    logger.error(msg, e);
                    throw new IllegalStateException(msg, e);
                }
            }
            if (needAdditionalValidation) {
                AgentConnectStatusAnswer answer = getAgentConnectStatusAnswer(attache);
                if (answer == null) {
                    logger.warn("Received empty agent connect status answer, reconnecting");
                    agent.getRequestHandler().submit(() -> agent.reconnect(link, null, forceConnect));
                    return;
                }
                Boolean lockAvailable = answer.isLockAvailable();
                Status status = answer.getHostStatus();
                if (Boolean.FALSE.equals(lockAvailable)) {
                    // startup is not complete; the scheduled task retries and registers the status updater then
                    logger.info("Host is locked and has state {} on {}, the startup command will be sent again later", status, link);
                    return;
                } else {
                    // without the startup answer the agent has no id and no ping watch, so a fresh connect is needed
                    logger.info("Host has state {} on {} but the startup answer was not received, reconnecting", status, link);
                    agent.getRequestHandler().submit(() -> agent.reconnect(link, null, forceConnect));
                    return;
                }
            }
            if (serverResource instanceof ResourceStatusUpdater) {
                ((ResourceStatusUpdater) serverResource).registerStatusUpdater(agent);
            }

        }

        public Agent getAgent() {
            return agent;
        }
    }

    interface AsyncSend {
        Agent getAgent();

        default <T> T send(ServerAttache attache, Command[] commands, Class<T> answerType,
                           int asyncCommandTimeoutSec) throws IOException {
            for (Command command : commands) {
                ThreadContextCommandUtil.setContextInCommand(command);
            }
            Link link = attache.getLink();
            String commandName = commands[0].getClass().getSimpleName();
            Long id = Optional.ofNullable(getAgent().getId()).orElse(-1L);
            Request request = new Request(id, -1, commands, true, false);
            Answer[] answers;
            try {
                answers = attache.send(request, asyncCommandTimeoutSec);
            } catch (OperationTimedoutException e) {
                String msg = String.format("Failed to retrieve answer for command %s to %s", commandName, link);
                logger.error(msg, e);
                throw new RuntimeException(msg, e);
            } catch (CloudException e) {
                String msg = String.format("Failed to send command %s to %s", commandName, link);
                logger.error(msg, e);
                Throwable cause = e.getCause();
                if (cause instanceof ClosedChannelException) {
                    throw (ClosedChannelException) cause;
                }
                throw new RuntimeException(msg, e);
            }
            if (ArrayUtils.isEmpty(answers)) {
                String msg = String.format("Received empty %s response from %s", commandName, link);
                logger.warn(msg);
                throw new IllegalArgumentException(msg);
            }
            Answer answer = answers[0];
            String details = answer.getDetails();
            if (!answer.getResult()) {
                String msg = String.format("Received unsuccessful %s response status from %s: %s", commandName, link,
                        details);
                logger.warn(msg);
                throw new IllegalArgumentException(msg);
            }
            String answerName = answer.getClass().getSimpleName();
            if (!answerType.isInstance(answer)) {
                String msg = String.format("Received unexpected %s response type %s from %s: %s", commandName,
                        answerName, link, details);
                logger.warn(msg);
                throw new IllegalArgumentException(msg);
            }
            return answerType.cast(answer);
        }
    }
}
