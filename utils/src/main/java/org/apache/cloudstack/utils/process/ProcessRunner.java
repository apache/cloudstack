//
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
//

package org.apache.cloudstack.utils.process;

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.LogManager;
import com.google.common.base.Preconditions;
import com.google.common.io.CharStreams;
import org.joda.time.Duration;

import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public final class ProcessRunner {
    protected Logger logger = LogManager.getLogger(getClass());

    // Default maximum timeout of 5 minutes for any command
    public static final Duration DEFAULT_MAX_TIMEOUT = new Duration(5 * 60 * 1000);
    private final ExecutorService executor;
    static final String SENSITIVE_ARGUMENT_MASK = "*****";

    /**
     * Joins the command for logging, with the argument after {@code -P} and the two arguments after
     * {@code password} (as in {@code ipmitool user set password <id> <password>}) masked.
     * The arguments are masked as a whole, so a password containing spaces is masked completely,
     * and masking does not depend on the name of the executable.
     */
    String removeCommandSensitiveInfoForLogging(List<String> commands) {
        List<String> commandLog = new ArrayList<>(commands.size());
        int argumentsToMask = 0;
        for (String argument : commands) {
            if (argumentsToMask > 0) {
                commandLog.add(SENSITIVE_ARGUMENT_MASK);
                argumentsToMask--;
            } else {
                commandLog.add(argument);
                argumentsToMask = countSensitiveArgumentsAfter(argument);
            }
        }
        return StringUtils.join(commandLog, " ").trim();
    }

    private static int countSensitiveArgumentsAfter(String argument) {
        if ("-P".equals(argument)) {
            return 1;
        }
        if ("password".equalsIgnoreCase(argument)) {
            return 2;
        }
        return 0;
    }

    public ProcessRunner(ExecutorService executor) {
        this.executor = executor;
    }

    /**
     * Executes a process with provided list of commands with a max default timeout
     * of 5 minutes
     *
     * @param commands list of string commands
     * @return returns process result
     */
    public ProcessResult executeCommands(final List<String> commands) {
        return executeCommands(commands, DEFAULT_MAX_TIMEOUT);
    }

    /**
     * Executes a process with provided list of commands with a given timeout that is less
     * than or equal to DEFAULT_MAX_TIMEOUT
     *
     * @param commands list of string commands
     * @param timeOut timeout duration
     * @return returns process result
     */
    public ProcessResult executeCommands(final List<String> commands, final Duration timeOut) {
        Preconditions.checkArgument(commands != null && timeOut != null
                && timeOut.getStandardSeconds() > 0L
                && (timeOut.compareTo(DEFAULT_MAX_TIMEOUT) <= 0)
                && executor != null);

        int retVal = -2;
        String stdOutput = null;
        String stdError = null;
        String commandLog = removeCommandSensitiveInfoForLogging(commands);

        try {
            logger.debug("Preparing command [{}] to execute.", commandLog);
            final Process process = new ProcessBuilder().command(commands).start();

            logger.debug("Submitting command [{}].", commandLog);
            final Future<Integer> processFuture = executor.submit(new Callable<Integer>() {
                @Override
                public Integer call() throws Exception {
                    return process.waitFor();
                }
            });
            try {
                logger.debug("Waiting for a response from command [{}]. Defined timeout: [{}].", commandLog,
                        timeOut.getStandardSeconds());
                retVal = processFuture.get(timeOut.getStandardSeconds(), TimeUnit.SECONDS);
            } catch (ExecutionException e) {
                logger.warn("Failed to complete the requested command [{}] due to execution error.", commandLog, e);
                retVal = -2;
                stdError = e.getMessage();
            } catch (TimeoutException e) {
                logger.warn("Failed to complete the requested command [{}] within timeout. Defined timeout: [{}].",
                        commandLog, timeOut.getStandardSeconds(), e);
                retVal = -1;
                stdError = "Operation timed out, aborted.";
            } finally {
                if (StringUtils.isEmpty(stdError)) {
                    stdOutput = CharStreams.toString(new InputStreamReader(process.getInputStream()));
                    stdError = CharStreams.toString(new InputStreamReader(process.getErrorStream()));
                }
                process.destroy();
            }

            logger.debug("Process standard output for command [{}]: [{}].", commandLog, stdOutput);
            logger.debug("Process standard error output command [{}]: [{}].", commandLog, stdError);
        } catch (IOException | InterruptedException e) {
            logger.error("Exception caught error running command [{}].", commandLog, e);
            stdError = e.getMessage();
        }
        return new ProcessResult(stdOutput, stdError, retVal);
    }
}
