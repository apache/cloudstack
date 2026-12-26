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

package com.cloud.utils.script;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.apache.commons.collections4.MapUtils;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.io.IOUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.cloudstack.trace.TraceScope;
import org.joda.time.Duration;

import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.Pair;
import com.cloud.utils.PropertiesUtil;
import com.cloud.utils.StringUtils;
import com.cloud.utils.concurrency.NamedThreadFactory;
import com.cloud.utils.script.OutputInterpreter.TimedOutLogger;

public class Script implements Callable<String> {
    protected static Logger LOGGER = LogManager.getLogger(Script.class);

    private final Logger _logger;

    public static final String ERR_EXECUTE = "execute.error";
    public static final String ERR_TIMEOUT = "timeout";
    static final String SCRIPT_SPAN_PREFIX = "script.exec ";
    static final String SCRIPT_NAME_ATTRIBUTE = "cloudstack.script.name";
    static final String SCRIPT_TIMEOUT_ATTRIBUTE = "cloudstack.script.timeout_ms";
    static final String SCRIPT_EXIT_CODE_ATTRIBUTE = "cloudstack.script.exit_code";
    private static final int DEFAULT_TIMEOUT = 3600 * 1000; /* 1 hour */
    private volatile boolean _isTimeOut = false;

    private boolean avoidLoggingCommand = false;
    private final Set<Integer> sensitiveArgIndices = new HashSet<>();

    private static final ScheduledExecutorService s_executors = Executors.newScheduledThreadPool(10, new NamedThreadFactory("Script"));

    String _workDir;
    ArrayList<String> _command;
    long _timeout;
    Process _process;
    Thread _thread;

    public boolean isTimeout() {
        return _isTimeOut;
    }

    public int getExitValue() {
        return _process.exitValue();
    }

    public void setAvoidLoggingCommand(boolean avoid) {
        avoidLoggingCommand = avoid;
    }

    public Script(String command, Duration timeout, Logger logger) {
        this(command, timeout.getMillis(), logger);
    }

    @Deprecated
    public Script(String command, long timeout, Logger logger) {
        _command = new ArrayList<String>();
        _command.add(command);
        _timeout = timeout;
        if (_timeout == 0) {
            /* always using default timeout 1 hour to avoid thread hang */
            _timeout = DEFAULT_TIMEOUT;
        }
        _process = null;
        _logger = logger != null ? logger : Script.LOGGER;
    }

    public Script(boolean runWithSudo, String command, Duration timeout, Logger logger) {
        this(runWithSudo, command, timeout.getMillis(), logger);
    }

    @Deprecated
    public Script(boolean runWithSudo, String command, long timeout, Logger logger) {
        this(command, timeout, logger);
        if (runWithSudo) {
            _command.add(0, "sudo");
        }
    }

    public Script(String command, Logger logger) {
        this(command, 0, logger);
    }

    public Script(String command) {
        this(command, 0, LOGGER);
    }

    public Script(String command, Duration timeout) {
        this(command, timeout.getMillis(), LOGGER);
    }

    @Deprecated
    public Script(String command, long timeout) {
        this(command, timeout, LOGGER);
    }

    public void add(String... params) {
        for (String param : params) {
            _command.add(param);
        }
    }

    public void add(String param) {
        _command.add(param);
    }

    public void addSensitive(String param) {
        _command.add(param);
        sensitiveArgIndices.add(_command.size() - 1);
    }

    public Script set(String name, String value) {
        _command.add(name);
        _command.add(value);
        return this;
    }

    public void setWorkDir(String workDir) {
        _workDir = workDir;
    }

    protected String buildCommandLine(String[] command) {
        StringBuilder builder = new StringBuilder();
        boolean obscureParam = false;
        for (int i = 0; i < command.length; i++) {
            String cmd = command[i];
            if (sanitizeViCmdParameter(cmd, builder)) {
                continue;
            }
            if (obscureParam || sensitiveArgIndices.contains(i)) {
                builder.append("******").append(" ");
                obscureParam = false;
            } else {
                builder.append(StringUtils.maskCephKey(cmd)).append(" ");
            }

            if ("-y".equals(cmd) || "-z".equals(cmd)) {
                obscureParam = true;
            }
        }
        return builder.toString();
    }

    private boolean sanitizeViCmdParameter(String cmd, StringBuilder builder) {
        if (StringUtils.isEmpty(cmd) || !cmd.startsWith("vi://")) {
            return false;
        }

        String[] tokens = cmd.split("@");
        if (tokens.length >= 2) {
            builder.append("vi://").append("******@").append(tokens[1]).append(" ");
        } else {
            builder.append("vi://").append("******").append(" ");
        }
        return true;
    }

    public long getTimeout() {
        return _timeout;
    }

    public String execute() {
        return execute(new OutputInterpreter.OutputLogger(_logger));
    }

    @Override
    public String toString() {
        String[] command = _command.toArray(new String[_command.size()]);
        return buildCommandLine(command);
    }

    static String stackTraceAsString(Throwable throwable) {
        //TODO: a StringWriter is bit to heavy weight
        try(StringWriter out = new StringWriter(); PrintWriter writer = new PrintWriter(out);) {
            throwable.printStackTrace(writer);
            return out.toString();
        } catch (IOException e) {
            return "";
        }
    }

    /**
     * Builds the error result of a failed process whose output was drained by the interpreter task.
     * Draining interpreters (e.g. {@link OutputInterpreter.AllLinesParser}) return null from interpret(),
     * and callers treat a null result as success, so a non-null value must always be returned here:
     * the task result, otherwise the output captured by the parser, otherwise the process exit value.
     */
    private String getDrainedErrorResult(Task task, OutputInterpreter interpreter) throws InterruptedException {
        String result = task.getResult();
        if (StringUtils.isBlank(result) && interpreter instanceof OutputInterpreter.AllLinesParser) {
            result = ((OutputInterpreter.AllLinesParser) interpreter).getLines();
        }
        return StringUtils.isNotBlank(result) ? result.trim() : String.valueOf(_process.exitValue());
    }

    public String execute(OutputInterpreter interpreter) {
        return executeInternal(interpreter, null);
    }

    public String execute(OutputInterpreter interpreter, Map<String, String> environment) {
        return executeInternal(interpreter, environment);
    }

    private String executeInternal(OutputInterpreter interpreter, Map<String, String> environment) {
        if (!TraceScope.inRecordedTrace()) {
            return executeProcess(interpreter, environment);
        }
        final String name = traceName(_command);
        try (TraceScope trace = TraceScope.child(SCRIPT_SPAN_PREFIX + name)) {
            // The arguments are not recorded: they can hold passwords and keys (see addSensitive and the callers
            // that pass credentials in bash -c command lines). They are in the debug log under the same trace id.
            trace.attr(SCRIPT_NAME_ATTRIBUTE, name).attr(SCRIPT_TIMEOUT_ATTRIBUTE, _timeout);
            final String result = executeProcess(interpreter, environment);
            // A non-zero exit is not a failure by itself (probes such as "mountpoint -q" report with it); callers
            // decide. The run itself failed only when it timed out or no process ran.
            if (_isTimeOut || ERR_TIMEOUT.equals(result)) {
                trace.error("timed out");
            } else {
                final Integer exitValue = exitValueIfExited();
                if (exitValue != null) {
                    trace.attr(SCRIPT_EXIT_CODE_ATTRIBUTE, exitValue.longValue());
                } else {
                    trace.error("not run");
                }
            }
            return result;
        }
    }

    /** sudo options that take the next word as their value ("sudo -u cloud cmd"). */
    private static final Set<String> SUDO_OPTIONS_WITH_VALUE = new HashSet<>(Arrays.asList("-u", "-g", "-C", "-p", "-r", "-t", "-U",
            "-D", "-R", "-T", "-h", "--user", "--group", "--close-from", "--prompt", "--role", "--type", "--other-user",
            "--chdir", "--chroot", "--command-timeout", "--host"));
    /** Short options of sudo that take a value: the rest of the word ("-uroot") or else the next word ("-nu root"). */
    private static final String SUDO_SHORT_OPTIONS_WITH_VALUE = "ugCprtUDRTh";
    private static final Pattern ENVIRONMENT_ASSIGNMENT = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*=.*");

    /**
     * Span name of a command line: the file name of the executable (after sudo, its options and environment
     * assignments), without any argument. A command that was given as one string (new Script("ls -l /x")) is cut at
     * the first blank.
     */
    static String traceName(List<String> command) {
        if (command == null || command.isEmpty()) {
            return "unknown";
        }
        int index = 0;
        if ("sudo".equals(new File(StringUtils.defaultString(command.get(0)).trim()).getName()) && command.size() > 1) {
            index = 1;
            while (index < command.size()) {
                final String word = StringUtils.defaultString(command.get(index));
                if ("--".equals(word)) {
                    index++;
                    while (index < command.size() && ENVIRONMENT_ASSIGNMENT.matcher(StringUtils.defaultString(command.get(index))).matches()) {
                        index++;
                    }
                    break;
                }
                if (SUDO_OPTIONS_WITH_VALUE.contains(word)) {
                    index += 2;
                } else if (isShortOptionGroup(word)) {
                    index += shortOptionGroupWords(word);
                } else if (word.startsWith("-") || ENVIRONMENT_ASSIGNMENT.matcher(word).matches()) {
                    index++;
                } else {
                    break;
                }
            }
            if (index >= command.size()) {
                return "sudo";
            }
        }
        String executable = StringUtils.defaultString(command.get(index)).trim();
        int blank = StringUtils.indexOfAny(executable, ' ', '\t');
        if (blank > 0) {
            executable = executable.substring(0, blank);
        }
        String name = new File(executable).getName();
        // never a value in a span name: a word with '=' is an assignment or an option value, not an executable
        return StringUtils.isEmpty(name) || name.contains("=") ? "unknown" : StringUtils.abbreviate(name, 64);
    }

    /** -n, -nu, -uroot and the like: one word of short options. */
    private static boolean isShortOptionGroup(String word) {
        return word.length() > 1 && word.charAt(0) == '-' && word.charAt(1) != '-';
    }

    /**
     * Words taken by a group of short options, read left to right like sudo does: the first option that takes a value
     * takes the rest of the word ("-uroot", "-nuroot": 1 word) or, when it ends the word, the next word ("-nu root": 2).
     */
    private static int shortOptionGroupWords(String word) {
        for (int i = 1; i < word.length(); i++) {
            if (SUDO_SHORT_OPTIONS_WITH_VALUE.indexOf(word.charAt(i)) >= 0) {
                return i == word.length() - 1 ? 2 : 1;
            }
        }
        return 1;
    }

    private Integer exitValueIfExited() {
        try {
            return _process == null ? null : _process.exitValue();
        } catch (IllegalThreadStateException e) {
            return null;
        }
    }

    private String executeProcess(OutputInterpreter interpreter, Map<String, String> environment) {
        String[] command = _command.toArray(new String[_command.size()]);
        String commandLine = buildCommandLine(command);
        if (_logger.isDebugEnabled() ) {
            _logger.debug(String.format("Executing command [%s].", commandLine));
        }

        try {
            _logger.trace(String.format("Creating process for command [%s].", commandLine));

            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectErrorStream(true);

            if (MapUtils.isNotEmpty(environment)) {
                Map<String, String> processEnvironment = pb.environment();
                processEnvironment.putAll(environment);
            }

            if (_workDir != null) {
                pb.directory(new File(_workDir));
            }

            _logger.trace(String.format("Starting process for command [%s].", commandLine));
            _process = pb.start();

            if (_process == null) {
                _logger.warn(String.format("Unable to execute command [%s] because no process was created.", commandLine));
                return "Unable to execute the command: " + command[0];
            }

            BufferedReader ir = new BufferedReader(new InputStreamReader(_process.getInputStream()));

            _thread = Thread.currentThread();
            ScheduledFuture<String> future = null;
            if (_timeout > 0) {
                _logger.trace(String.format(
                        "Scheduling the execution of command [%s] with a timeout of [%s] milliseconds.",
                        commandLine, _timeout));
                future = s_executors.schedule(this, _timeout, TimeUnit.MILLISECONDS);
            }

            long processPid = _process.pid();
            Task task = null;
            if (interpreter != null && interpreter.drain()) {
                _logger.trace(String.format("Executing interpreting task of process [%s] for command [%s].",
                        processPid, commandLine));
                task = new Task(interpreter, ir);
                s_executors.execute(task);
            }

            while (true) {
                _logger.trace(String.format("Attempting process [%s] execution for command [%s] with timeout [%s].",
                        processPid, commandLine, _timeout));
                try {
                    if (_process.waitFor(_timeout, TimeUnit.MILLISECONDS)) {
                        _logger.trace(String.format(
                                "Process [%s] execution for command [%s] completed within timeout period [%s].",
                                processPid, commandLine,
                                _timeout));
                        if (_process.exitValue() == 0) {
                            _logger.debug(String.format("Successfully executed process [%s] for command [%s].",
                                    processPid, commandLine));
                            if (interpreter != null) {
                                if (interpreter.drain()) {
                                    _logger.trace(
                                            String.format("Returning task result of process [%s] for command [%s].",
                                                    processPid, commandLine));
                                    return task.getResult();
                                }
                                _logger.trace(
                                        String.format("Returning interpretation of process [%s] for command [%s].",
                                                processPid, commandLine));
                                return interpreter.interpret(ir);
                            } else {
                                // null return exitValue apparently
                                _logger.trace(String.format("Process [%s] for command [%s] exited with value [%s].",
                                        processPid, commandLine,
                                        _process.exitValue()));
                                return String.valueOf(_process.exitValue());
                            }
                        } else {
                            _logger.warn(String.format("Execution of process [%s] for command [%s] failed.",
                                    processPid, commandLine));
                            break;
                        }
                    }
                } catch (InterruptedException e) {
                    if (!_isTimeOut) {
                        _logger.debug(String.format(
                                "Exception [%s] occurred; however, it was not a timeout. Therefore, proceeding with the execution of process [%s] for command [%s].",
                                e.getMessage(), processPid, commandLine), e);
                        continue;
                    }
                } finally {
                    if (future != null) {
                        future.cancel(false);
                    }
                    Thread.interrupted();
                }

                TimedOutLogger log = new TimedOutLogger(_process);
                Task timedoutTask = new Task(log, ir);

                _logger.trace(String.format("Running timed out task of process [%s] for command [%s].", processPid,
                        commandLine));
                timedoutTask.run();
                _logger.warn(String.format("Process [%s] for command [%s] timed out. Output is [%s].", processPid,
                            commandLine, StringUtils.maskCephKey(timedoutTask.getResult())));

                return ERR_TIMEOUT;
            }

            _logger.debug(String.format("Exit value of process [%s] for command [%s] is [%s].", processPid,
                    commandLine, _process.exitValue()));

            BufferedReader reader = new BufferedReader(new InputStreamReader(_process.getInputStream()), 128);

            String error;
            if (interpreter != null) {
                error = interpreter.drain() ? getDrainedErrorResult(task, interpreter) : interpreter.processError(reader);
            } else {
                error = String.valueOf(_process.exitValue());
            }
            error = StringUtils.maskCephKey(error);

            _logger.warn(String.format("Process [%s] for command [%s] encountered the error: [%s].", processPid,
                    commandLine, error));

            return error;
        } catch (SecurityException ex) {
            _logger.warn(String.format(
                    "Exception [%s] occurred. This may be due to an attempt of executing command [%s] as non root.",
                    ex.getMessage(), commandLine),
                    ex);
            return stackTraceAsString(ex);
        } catch (Exception ex) {
            _logger.warn(String.format("Exception [%s] occurred when attempting to run command [%s].",
                    ex.getMessage(), commandLine), ex);
            return stackTraceAsString(ex);
        } finally {
            if (_process != null) {
                _logger.trace(
                        String.format("Destroying process [%s] for command [%s].", _process.pid(), commandLine));
                IOUtils.closeQuietly(_process.getErrorStream());
                IOUtils.closeQuietly(_process.getOutputStream());
                IOUtils.closeQuietly(_process.getInputStream());
                _process.destroyForcibly();
            }
        }
    }

    public String executeIgnoreExitValue(OutputInterpreter interpreter, int exitValue) {
        String[] command = _command.toArray(new String[_command.size()]);
        String commandLine = buildCommandLine(command);

        if (_logger.isDebugEnabled()) {
            _logger.debug(String.format("Executing: %s", commandLine));
        }

        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectErrorStream(true);
            if (_workDir != null)
                pb.directory(new File(_workDir));

            _process = pb.start();
            if (_process == null) {
                _logger.warn(String.format("Unable to execute: %s", commandLine));
                return String.format("Unable to execute the command: %s", command[0]);
            }

            BufferedReader ir = new BufferedReader(new InputStreamReader(_process.getInputStream()));

            _thread = Thread.currentThread();
            ScheduledFuture<String> future = null;
            if (_timeout > 0) {
                future = s_executors.schedule(this, _timeout, TimeUnit.MILLISECONDS);
            }

            Task task = null;
            if (interpreter != null && interpreter.drain()) {
                task = new Task(interpreter, ir);
                s_executors.execute(task);
            }

            while (true) {
                _logger.debug(String.format("Executing while with timeout : %d", _timeout));
                try {
                    //process execution completed within timeout period
                    if (_process.waitFor(_timeout, TimeUnit.MILLISECONDS)) {
                        //process completed successfully
                        if (_process.exitValue() == 0 || _process.exitValue() == exitValue) {
                            _logger.debug("Execution is successful.");
                            String result;
                            String method;
                            if (interpreter != null) {
                                _logger.debug("interpreting the result...");
                                method = "result interpretation of execution: ";
                                result= interpreter.drain() ? task.getResult() : interpreter.interpret(ir);
                            } else {
                                // null return exitValue apparently
                                method = "return code of execution: ";
                                result = String.valueOf(_process.exitValue());
                            }
                            _logger.debug(method + StringUtils.maskCephKey(result));
                            return result;
                        } else { //process failed
                            break;
                        }
                    } //timeout
                } catch (InterruptedException e) {
                    if (!_isTimeOut) {
                        /*
                         * This is not timeout, we are interrupted by others,
                         * continue
                         */
                        _logger.debug("We are interrupted but it's not a timeout, just continue");
                        continue;
                    }
                } finally {
                    if (future != null) {
                        future.cancel(false);
                    }
                    Thread.interrupted();
                }

                //timeout without completing the process
                TimedOutLogger log = new TimedOutLogger(_process);
                Task timedoutTask = new Task(log, ir);

                timedoutTask.run();
                _logger.warn(String.format("Timed out: %s.  Output is: %s", commandLine,
                            StringUtils.maskCephKey(timedoutTask.getResult())));

                return ERR_TIMEOUT;
            }

            _logger.debug(String.format("Exit value is %d", _process.exitValue()));

            BufferedReader reader = new BufferedReader(new InputStreamReader(_process.getInputStream()), 128);

            String error;
            if (interpreter != null) {
                error = interpreter.drain() ? getDrainedErrorResult(task, interpreter) : interpreter.processError(reader);
            } else {
                error = String.valueOf(_process.exitValue());
            }
            error = StringUtils.maskCephKey(error);

            if (_logger.isDebugEnabled()) {
                _logger.debug(error);
            }
            return error;
        } catch (SecurityException ex) {
            _logger.warn("Security Exception....not running as root?", ex);
            return stackTraceAsString(ex);
        } catch (Exception ex) {
            _logger.warn(String.format("Exception: %s", commandLine), ex);
            return stackTraceAsString(ex);
        } finally {
            if (_process != null) {
                IOUtils.closeQuietly(_process.getErrorStream());
                IOUtils.closeQuietly(_process.getOutputStream());
                IOUtils.closeQuietly(_process.getInputStream());
                _process.destroyForcibly();
            }
        }
    }

    @Override
    public String call() {
        try {
            _logger.trace("Checking exit value of process");
            _process.exitValue();
            _logger.trace("Script ran within the allocated time");
        } catch (IllegalThreadStateException e) {
            _logger.warn("Interrupting script.");
            _isTimeOut = true;
            _thread.interrupt();
        }
        return null;
    }

    public static class Task implements Runnable {
        OutputInterpreter interpreter;
        BufferedReader reader;
        String result;
        boolean done;

        public Task(OutputInterpreter interpreter, BufferedReader reader) {
            this.interpreter = interpreter;
            this.reader = reader;
            result = null;
        }

        @Override
        public void run() {
            synchronized(this) {
                done = false;
                try {
                    result = interpreter.interpret(reader);
                } catch (IOException ex) {
                    result = stackTraceAsString(ex);
                } catch (Exception ex) {
                    result = stackTraceAsString(ex);
                } finally {
                    done = true;
                    notifyAll();
                    IOUtils.closeQuietly(reader);
                }
            }
        }

        public synchronized String getResult() throws InterruptedException {
            if (!done) {
                wait();
            }
            return result;
        }
    }

    public static String findScript(String path, String script) {
        LOGGER.debug("Looking for " + script + " in the classpath");

        URL url = ClassLoader.getSystemResource(script);
        LOGGER.debug("System resource: " + url);
        File file = null;
        if (url != null) {
            file = new File(url.getFile());
            LOGGER.debug("Absolute path =  " + file.getAbsolutePath());
            return file.getAbsolutePath();
        }

        if (path == null) {
            LOGGER.warn("No search path specified, unable to look for " + script);
            return null;
        }
        path = path.replace("/", File.separator);

        /**
         * Look in WEB-INF/classes of the webapp
         * URI workaround the URL encoding of url.getFile
         */
        if (path.endsWith(File.separator)) {
            url = Script.class.getClassLoader().getResource(path + script);
        } else {
            url = Script.class.getClassLoader().getResource(path + File.separator + script);
        }
        LOGGER.debug("Classpath resource: " + url);
        if (url != null) {
            try {
                file = new File(new URI(url.toString()).getPath());
                LOGGER.debug("Absolute path =  " + file.getAbsolutePath());
                return file.getAbsolutePath();
            } catch (URISyntaxException e) {
                LOGGER.warn("Unable to convert " + url.toString() + " to a URI");
            }
        }

        if (path.endsWith(File.separator)) {
            path = path.substring(0, path.lastIndexOf(File.separator));
        }

        if (path.startsWith(File.separator)) {
            // Path given was absolute so we assume the caller knows what they want.
            file = new File(path + File.separator + script);
            return file.exists() ? file.getAbsolutePath() : null;
        }

        LOGGER.debug("Looking for " + script);
        String search = null;
        for (int i = 0; i < 3; i++) {
            if (i == 0) {
                String cp = Script.class.getResource(Script.class.getSimpleName() + ".class").toExternalForm();
                int begin = cp.indexOf(File.separator);

                // work around with the inconsistency of java classpath and file separator on Windows 7
                if (begin < 0)
                    begin = cp.indexOf('/');

                int endBang = cp.lastIndexOf("!");
                int end = cp.lastIndexOf(File.separator, endBang);
                if (end < 0)
                    end = cp.lastIndexOf('/', endBang);
                if (end < 0)
                    cp = cp.substring(begin);
                else
                    cp = cp.substring(begin, end);

                LOGGER.debug("Current binaries reside at " + cp);
                search = cp;
            } else if (i == 1) {
                LOGGER.debug("Searching in environment.properties");
                try {
                    final File propsFile = PropertiesUtil.findConfigFile("environment.properties");
                    if (propsFile == null) {
                        LOGGER.debug("environment.properties could not be opened");
                    } else {
                        final Properties props = PropertiesUtil.loadFromFile(propsFile);
                        search = props.getProperty("paths.script");
                    }
                } catch (IOException e) {
                    LOGGER.debug("environment.properties could not be opened");
                    continue;
                }
                LOGGER.debug("environment.properties says scripts should be in " + search);
            } else {
                LOGGER.debug("Searching in the current directory");
                search = ".";
            }

            search += File.separatorChar + path + File.separator;
            do {
                search = search.substring(0, search.lastIndexOf(File.separator));
                file = new File(search + File.separator + script);
                LOGGER.debug("Looking for " + script + " in " + file.getAbsolutePath());
            } while (!file.exists() && search.lastIndexOf(File.separator) != -1);

            if (file.exists()) {
                return file.getAbsolutePath();
            }

        }

        search = System.getProperty("paths.script");

        search += File.separatorChar + path + File.separator;
        do {
            search = search.substring(0, search.lastIndexOf(File.separator));
            file = new File(search + File.separator + script);
            LOGGER.debug("Looking for " + script + " in " + file.getAbsolutePath());
        } while (!file.exists() && search.lastIndexOf(File.separator) != -1);

        if (file.exists()) {
            return file.getAbsolutePath();
        }

        LOGGER.warn("Unable to find script " + script);
        return null;
    }

    private static String runScript(Script s) {
        OutputInterpreter.OneLineParser parser = new OutputInterpreter.OneLineParser();
        if (s.execute(parser) != null)
            return null;

        String result = parser.getLine();
        if (result == null || result.trim().isEmpty())
            return null;
        else
            return result.trim();
    }

    public static String runSimpleBashScript(String command, int timeout) {
        Script s = new Script("/bin/bash", timeout);
        s.add("-c");
        s.add(command);
        return runScript(s);
    }

    public static String runSimpleBashScript(String command) {
        return Script.runSimpleBashScript(command, 0);
    }

    public static String getExecutableAbsolutePath(String executable) {
        for (String dirName : System.getenv("PATH").split(File.pathSeparator)) {
            File file = new File(dirName, executable);
            if (file.isFile() && file.canExecute()) {
                return file.getAbsolutePath();
            }
        }
        return executable;
    }

    private static Script getScriptForCommandRun(long timeout, String... command) {
        Script s = new Script(command[0], timeout);
        if (command.length > 1) {
            for (int i = 1; i < command.length; ++i) {
                s.add(command[i]);
            }
        }
        return s;
    }

    private static Script getScriptForCommandRun(String... command) {
        return getScriptForCommandRun(0, command);
    }

    public static String executeCommand(String... command) {
        return runScript(getScriptForCommandRun(command));
    }

    /**
     * Execute command and return standard output and standard error.
     *
     * @param command OS command to be executed
     * @return {@link Pair} with standard output as first and standard error as second field
     */
    public static Pair<String, String> executeCommand(String command) {
        // wrap command into bash
        Script script = new Script("/bin/bash");
        script.add("-c");
        script.add(command);

        // parse all lines from the output
        OutputInterpreter.AllLinesParser parser = new OutputInterpreter.AllLinesParser();
        String stdErr = script.execute(parser);
        String stdOut = parser.getLines();
        LOGGER.debug(String.format("Command [%s] result - stdout: [%s], stderr: [%s]", command, stdOut, stdErr));
        return new Pair<>(stdOut, stdErr);
    }

    public static int executeCommandForExitValue(long timeout, String... command) {
        return runScriptForExitValue(getScriptForCommandRun(timeout, command));
    }

    public static int executeCommandForExitValue(String... command) {
        return executeCommandForExitValue(0, command);
    }

    private static void cleanupProcesses(AtomicReference<List<Process>> processesRef) {
        List<Process> processes = processesRef.get();
        if (CollectionUtils.isNotEmpty(processes)) {
            for (Process process : processes) {
                if (process == null) {
                    continue;
                }
                LOGGER.trace(String.format("Cleaning up process [%s] from piped commands.", process.pid()));
                IOUtils.closeQuietly(process.getErrorStream());
                IOUtils.closeQuietly(process.getOutputStream());
                IOUtils.closeQuietly(process.getInputStream());
                process.destroyForcibly();
            }
        }
    }

    public static Pair<Integer, String> executePipedCommands(List<String[]> commands, long timeout) {
        if (timeout <= 0) {
            timeout = DEFAULT_TIMEOUT;
        }
        final AtomicReference<List<Process>> processesRef = new AtomicReference<>();
        Callable<Pair<Integer, String>> commandRunner = () -> {
            List<ProcessBuilder> builders = commands.stream().map(ProcessBuilder::new).collect(Collectors.toList());
            List<Process> processes = ProcessBuilder.startPipeline(builders);
            processesRef.set(processes);
            Process last = processes.get(processes.size()-1);
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(last.getInputStream()))) {
                String line;
                StringBuilder output = new StringBuilder();
                while ((line = reader.readLine()) != null) {
                    output.append(line).append(System.lineSeparator());
                }
                last.waitFor();
                LOGGER.debug("Piped commands executed successfully");
                return new Pair<>(last.exitValue(), output.toString());
            } catch (IOException | InterruptedException e) {
                LOGGER.error("Error executing piped commands", e);
                return new Pair<>(-1, stackTraceAsString(e));
            }
        };

        Future<Pair<Integer, String>> future = s_executors.submit(commandRunner);
        Pair<Integer, String> result = new Pair<>(-1, ERR_EXECUTE);
        try {
            result = future.get(timeout, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            LOGGER.error("Piped command execution timed out, attempting to terminate the processes.");
            future.cancel(true);
            result.second(ERR_TIMEOUT);
        } catch (InterruptedException | ExecutionException e) {
            LOGGER.error("Error executing piped commands", e);
        } finally {
            cleanupProcesses(processesRef);
        }
        return result;
    }

    private static int runScriptForExitValue(Script s) {
        String result = s.execute(null);
        if (result == null || result.trim().isEmpty())
            return -1;
        else {
            try {
                return Integer.parseInt(result.trim());
            } catch (NumberFormatException e) {
                return -1;
            }
        }
    }

    public static int runSimpleBashScriptForExitValue(String command) {
        return runSimpleBashScriptForExitValue(command, 0, false);
    }

    public static int runSimpleBashScriptForExitValueAvoidLogging(String command) {
        return runSimpleBashScriptForExitValue(command, 0, true);
    }

    /**
     * Executes a bash script and returns the exit value of the script.
     *
     * @param command
     *         The bash command to be executed.
     * @param timeout
     *         The maximum time (in milliseconds) that the script is allowed to run before it is forcibly terminated.
     * @param avoidLogging
     *         If set to true, some logging is avoided.
     *
     * @return The exit value of the script. Returns -1 if the result is null or empty, or if it cannot be parsed into
     *         an integer which can happen in case of a timeout.
     */
    public static int runSimpleBashScriptForExitValue(String command, int timeout, boolean avoidLogging) {

        Script s = new Script("/bin/bash", timeout);
        s.add("-c");
        s.add(command);
        s.setAvoidLoggingCommand(avoidLogging);
        return runScriptForExitValue(s);
    }

    public static String runBashScriptIgnoreExitValue(String command, int exitValue) {
        return runBashScriptIgnoreExitValue(command, exitValue, 0);
    }

    public static String runBashScriptIgnoreExitValue(String command, int exitValue, int timeout) {

        Script s = new Script("/bin/bash", timeout);
        s.add("-c");
        s.add(command);

        OutputInterpreter.AllLinesParser parser = new OutputInterpreter.AllLinesParser();
        s.executeIgnoreExitValue(parser, exitValue);

        String result = parser.getLines();
        if (result == null || result.trim().isEmpty()) {
            return null;
        } else {
            return result.trim();
        }
    }

    public static String runSimpleBashScriptWithFullResult(String command, int timeout) {
        Script script = new Script("/bin/bash", Duration.standardSeconds(timeout));
        script.add("-c");
        script.add(command);

        OutputInterpreter.AllLinesParser parser = new OutputInterpreter.AllLinesParser();

        if (script.execute(parser) != null) {
            throw new CloudRuntimeException(String.format("Error executing command [%s]", script));
        }
        return parser.getLines();
    }
}
