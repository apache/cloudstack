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
package com.cloud.agent.manager;

import java.io.IOException;
import java.util.TreeSet;
import java.util.EnumSet;
import java.util.function.Consumer;
import com.cloud.utils.backoff.BackoffFactory;
import com.cloud.utils.backoff.BackoffAlgorithm;
import com.cloud.exception.InvalidParameterValueException;
import org.apache.cloudstack.framework.config.ValidatedConfigKey;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.channels.ClosedChannelException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import javax.inject.Inject;
import javax.naming.ConfigurationException;

import com.cloud.agent.api.AgentConnectStatusAnswer;
import com.cloud.agent.api.AgentConnectStatusCommand;
import com.cloud.cluster.ManagementServerAddressUtil;
import com.cloud.event.EventTypes;
import com.cloud.exception.OperationCancelledException;
import com.cloud.utils.DateUtil;
import com.cloud.utils.Profiler;
import com.cloud.utils.StringUtils;
import com.cloud.utils.backoff.impl.ExponentialWithJitterBackoff;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.apache.cloudstack.agent.lb.IndirectAgentLB;
import org.apache.cloudstack.annotation.dao.AnnotationDao;
import org.apache.cloudstack.ca.CAManager;
import org.apache.cloudstack.command.ReconcileCommandService;
import org.apache.cloudstack.command.ReconcileCommandUtils;
import org.apache.cloudstack.command.ReconcileCommandVO;
import org.apache.cloudstack.command.dao.ReconcileCommandDao;
import org.apache.cloudstack.engine.orchestration.service.NetworkOrchestrationService;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.framework.config.ConfigKeyUtil;
import org.apache.cloudstack.framework.config.Configurable;
import org.apache.cloudstack.framework.config.dao.ConfigurationDao;
import org.apache.cloudstack.framework.jobs.AsyncJob;
import org.apache.cloudstack.framework.jobs.AsyncJobExecutionContext;
import org.apache.cloudstack.framework.jobs.AsyncJobManager;
import org.apache.cloudstack.framework.jobs.impl.AsyncJobVO;
import org.apache.cloudstack.jobs.JobInfo;
import org.apache.cloudstack.maintenance.ManagementServerMaintenanceListener;
import org.apache.cloudstack.maintenance.ManagementServerMaintenanceManager;
import org.apache.cloudstack.managed.context.ManagedContextRunnable;
import org.apache.cloudstack.management.ManagementServerHost;
import org.apache.cloudstack.outofbandmanagement.dao.OutOfBandManagementDao;
import org.apache.cloudstack.threadcontext.ThreadContextCommandUtil;
import org.apache.cloudstack.utils.identity.ManagementServerNode;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.collections.MapUtils;
import org.apache.commons.lang3.BooleanUtils;
import org.apache.commons.lang3.ObjectUtils;

import com.cloud.agent.AgentManager;
import com.cloud.agent.Listener;
import com.cloud.agent.StartupCommandProcessor;
import com.cloud.agent.api.AgentControlAnswer;
import com.cloud.agent.api.AgentControlCommand;
import com.cloud.agent.api.Answer;
import com.cloud.agent.api.CheckHealthCommand;
import com.cloud.agent.api.Command;
import com.cloud.agent.api.PingAnswer;
import com.cloud.agent.api.PingCommand;
import com.cloud.agent.api.PingRoutingCommand;
import com.cloud.agent.api.ReadyAnswer;
import com.cloud.agent.api.ReadyCommand;
import com.cloud.agent.api.SetHostParamsCommand;
import com.cloud.agent.api.ShutdownCommand;
import com.cloud.agent.api.StartupAnswer;
import com.cloud.agent.api.StartupCommand;
import com.cloud.agent.api.StartupProxyCommand;
import com.cloud.agent.api.StartupRoutingCommand;
import com.cloud.agent.api.StartupSecondaryStorageCommand;
import com.cloud.agent.api.StartupStorageCommand;
import com.cloud.agent.api.UnsupportedAnswer;
import com.cloud.agent.transport.Request;
import com.cloud.agent.transport.Response;
import com.cloud.alert.AlertManager;
import com.cloud.cluster.ManagementServerHostVO;
import com.cloud.cluster.dao.ManagementServerHostDao;
import com.cloud.configuration.Config;
import com.cloud.configuration.ManagementServiceConfiguration;
import com.cloud.dc.ClusterVO;
import com.cloud.dc.DataCenterVO;
import com.cloud.dc.HostPodVO;
import com.cloud.dc.dao.ClusterDao;
import com.cloud.dc.dao.DataCenterDao;
import com.cloud.dc.dao.HostPodDao;
import com.cloud.exception.AgentUnavailableException;
import com.cloud.exception.ConnectionException;
import com.cloud.exception.OperationTimedoutException;
import com.cloud.exception.UnsupportedVersionException;
import com.cloud.ha.HighAvailabilityManager;
import com.cloud.host.Host;
import com.cloud.host.DetailVO;
import com.cloud.host.HostVO;
import com.cloud.host.Status;
import com.cloud.host.Status.Event;
import com.cloud.host.dao.HostDao;
import com.cloud.host.dao.HostDetailsDao;
import com.cloud.hypervisor.Hypervisor.HypervisorType;
import com.cloud.hypervisor.HypervisorGuruManager;
import com.cloud.org.Cluster;
import com.cloud.resource.Discoverer;
import com.cloud.resource.ResourceManager;
import com.cloud.resource.ResourceState;
import com.cloud.resource.ServerResource;
import com.cloud.utils.NumbersUtil;
import com.cloud.utils.Pair;
import com.cloud.utils.component.ManagerBase;
import com.cloud.utils.concurrency.NamedThreadFactory;
import com.cloud.utils.db.DB;
import com.cloud.utils.db.EntityManager;
import com.cloud.utils.db.GlobalLock;
import com.cloud.utils.db.QueryBuilder;
import com.cloud.utils.db.SearchCriteria.Op;
import com.cloud.utils.db.TransactionLegacy;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.exception.HypervisorVersionChangedException;
import com.cloud.utils.exception.NioConnectionException;
import com.cloud.utils.exception.TaskExecutionException;
import com.cloud.utils.fsm.NoTransitionException;
import com.cloud.utils.fsm.StateMachine2;
import com.cloud.utils.nio.HandlerFactory;
import com.cloud.utils.nio.Link;
import com.cloud.utils.nio.NioServer;
import com.cloud.utils.nio.Task;
import com.cloud.utils.time.InaccurateClock;

import static org.apache.cloudstack.jobs.AsyncJobService.CancelledJobInterval;

import static com.cloud.utils.backoff.BackoffFactory.BACKOFF_IMPLEMENTATION_KEY;
import static com.cloud.utils.backoff.impl.ExponentialWithJitterBackoff.MAX_DELAY_MS_CONFIG_KEY;
import static com.cloud.utils.backoff.impl.ExponentialWithJitterBackoff.MAX_DELAY_MS_DEFAULT;
import static com.cloud.utils.backoff.impl.ExponentialWithJitterBackoff.MIN_DELAY_MS_CONFIG_KEY;
import static com.cloud.utils.backoff.impl.ExponentialWithJitterBackoff.MIN_DELAY_MS_DEFAULT;

/**
 * Implementation of the Agent Manager. This class controls the connection to the agents.
 **/
public class AgentManagerImpl extends ManagerBase implements AgentManager, HandlerFactory, ManagementServerMaintenanceListener, Configurable {

    /**
     * Base timeout in seconds to obtain {@link GlobalLock#lock(int)}.
     */
    private static final int BASE_TIMEOUT_SEC = 60;
    /**
     * Jitter in seconds to obtain {@link GlobalLock#lock(int)}
     */
    private static final int JITTER_TIMEOUT_SEC = 15;

    /**
     * Those statuses used in
     * {@link AgentManagerImpl#handleDisconnectWithoutInvestigation(AgentAttache, Event, boolean, boolean)}
     * to identify Host status as connected
     */
    private static final Set<Status> HOST_STATUSES_CONNECTED = Set.of(Status.Up, Status.Alert, Status.Connecting, Status.Creating, Status.Rebalancing);

    /**
     * _agents is a ConcurrentHashMap, but it is used from within a synchronized block. This will be reported by findbugs as JLM_JSR166_UTILCONCURRENT_MONITORENTER. Maybe a
     * ConcurrentHashMap is not the right thing to use here, but i'm not sure so i leave it alone.
     */
    protected ConcurrentHashMap<Long, AgentAttache> _agents = new ConcurrentHashMap<>(10007);
    protected List<Pair<Integer, Listener>> _hostMonitors = new ArrayList<>(17);
    protected List<Pair<Integer, Listener>> _cmdMonitors = new ArrayList<>(17);
    protected List<Pair<Integer, StartupCommandProcessor>> _creationMonitors = new ArrayList<>(17);
    protected List<Long> _loadingAgents = new ArrayList<>();
    protected Map<String, Integer> _commandTimeouts = new HashMap<>();
    private int _monitorId = 0;
    // a job can have several commands in flight on several hosts
    protected final Map<Long, Set<Pair<Long, Long>>> _jobToHostIdAndReqSequenceMap = new ConcurrentHashMap<>();
    // sticky on purpose: workers consult it after the job row has been finalised
    protected final Map<Long, CancelledJob> _cancelledJobs = new ConcurrentHashMap<>();

    protected static final class CancelledJob {
        final long since = System.currentTimeMillis();
        volatile boolean handedToWorker;
        // a refused attempt is retried, but not on every check and not while another thread is at it
        volatile long retryAfter;
        volatile int refusals;
        final AtomicBoolean attempting = new AtomicBoolean();
    }
    private static final long CANCELLED_JOB_MEMORY_MS = TimeUnit.HOURS.toMillis(1);
    protected static final long CANCEL_RETRY_MS = TimeUnit.SECONDS.toMillis(10);

    @Inject
    protected CAManager caService;
    @Inject
    protected EntityManager _entityMgr;

    protected NioServer _connection;
    @Inject
    protected HostDao _hostDao = null;
    @Inject
    protected HostDetailsDao _hostDetailsDao = null;
    @Inject
    private ManagementServerHostDao _mshostDao;
    @Inject
    protected OutOfBandManagementDao outOfBandManagementDao;
    @Inject
    protected DataCenterDao _dcDao = null;
    @Inject
    protected HostPodDao _podDao = null;
    @Inject
    protected ConfigurationDao _configDao = null;
    @Inject
    protected ClusterDao _clusterDao = null;
    @Inject
    protected AsyncJobManager asyncJobManager = null;

    @Inject
    protected HighAvailabilityManager _haMgr = null;
    @Inject
    protected AlertManager _alertMgr = null;
    @Inject
    protected ReconcileCommandService reconcileCommandService;
    @Inject
    ReconcileCommandDao reconcileCommandDao;

    @Inject
    protected HypervisorGuruManager _hvGuruMgr;

    @Inject
    protected IndirectAgentLB indirectAgentLB;

    @Inject
    private ManagementServerMaintenanceManager managementServerMaintenanceManager;

    protected int _retry = 2;

    protected long _nodeId = -1;

    protected ExecutorService _executor;
    protected ThreadPoolExecutor _connectExecutor;
    protected ScheduledExecutorService _directAgentExecutor;
    protected ScheduledExecutorService _cronJobExecutor;
    protected ScheduledExecutorService _monitorExecutor;
    protected ScheduledExecutorService _cancelledJobsCheckExecutor;

    private int _directAgentThreadCap;

    private List<String> lastAgents = null;

    protected StateMachine2<Status, Status.Event, Host> _statusStateMachine = Status.getStateMachine();
    private final ConcurrentHashMap<Long, Long> _pingMap = new ConcurrentHashMap<>(10007);
    private int maxConcurrentNewAgentConnections;
    private final ConcurrentHashMap<String, Long> newAgentConnections = new ConcurrentHashMap<>();
    protected ScheduledExecutorService newAgentConnectionsMonitor;
    private final ConcurrentHashMap<String, Boolean> _processingAgentGuids = new ConcurrentHashMap<>();

    private boolean _reconcileCommandsEnabled = false;
    private Integer _reconcileCommandInterval;
    private Random _random = new SecureRandom();

    @Inject
    ResourceManager _resourceMgr;
    @Inject
    ManagementServiceConfiguration mgmtServiceConf;
    @Inject
    private AnnotationDao annotationDao;

    protected final ConfigKey<Integer> Workers = new ConfigKey<>("Advanced", Integer.class, "workers", "5",
            "Number of worker threads handling remote agent connections.", false);
    protected final ConfigKey<Integer> Port = new ConfigKey<>("Advanced", Integer.class, "port", "8250", "Port to listen on for remote (indirect) agent connections.", false);
    protected final ConfigKey<Integer> RemoteAgentSslHandshakeTimeout = new ConfigKey<>("Advanced",
            Integer.class, "agent.ssl.handshake.timeout", "30",
            "Seconds after which SSL handshake times out during remote (indirect) agent connections.", false);
    protected final ConfigKey<Integer> RemoteAgentMaxConcurrentNewConnections = new ConfigKey<>("Advanced",
            Integer.class, "agent.max.concurrent.new.connections", "0",
            "Number of maximum concurrent new connections server allows for remote (indirect) agents. " +
                    "If set to zero (default value) then no limit will be enforced on concurrent new connections",
            false);
    protected final ConfigKey<Integer> RemoteAgentNewConnectionsMonitorInterval = new ConfigKey<>("Advanced", Integer.class, "agent.connections.monitor.interval", "1800",
            "Time in seconds to monitor the new agent connections and cleanup the expired connections.", false);
    protected final ConfigKey<Integer> AlertWait = new ConfigKey<>("Advanced", Integer.class, "alert.wait", "1800",
            "Seconds to wait before alerting on a disconnected agent", true);
    protected final ConfigKey<Integer> DirectAgentLoadSize = new ConfigKey<>("Advanced", Integer.class, "direct.agent.load.size", "16",
            "The number of direct agents to load each time", false);
    protected final ConfigKey<Integer> DirectAgentPoolSize = new ConfigKey<>("Advanced", Integer.class, "direct.agent.pool.size", "500",
            "Default size for DirectAgentPool", false);
    protected final ConfigKey<Float> DirectAgentThreadCap = new ConfigKey<>("Advanced", Float.class, "direct.agent.thread.cap", "1",
            "Percentage (as a value between 0 and 1) of direct.agent.pool.size to be used as upper thread cap for a single direct agent to process requests", false);
    protected final ConfigKey<Boolean> CheckTxnBeforeSending = new ConfigKey<>("Developer", Boolean.class, "check.txn.before.sending.agent.commands", "false",
            "This parameter allows developers to enable a check to see if a transaction wraps commands that are sent to the resource.  This is not to be enabled on production systems.", true);

    protected final ConfigKey<String> BackoffConfiguration = new ValidatedConfigKey<>("Advanced", String.class, "backoff.configuration", String.format("%s=%s;%s=%s;%s=%s", BACKOFF_IMPLEMENTATION_KEY,
            ExponentialWithJitterBackoff.class.getName(), MIN_DELAY_MS_CONFIG_KEY, MIN_DELAY_MS_DEFAULT,
            MAX_DELAY_MS_CONFIG_KEY, MAX_DELAY_MS_DEFAULT),
            "Backoff algorithm configuration in format key1=value1;key2=value2;...", true, ConfigKey.Scope.Global, null,
            AgentManagerImpl::validateBackoffConfiguration);
    protected final ConfigKey<Integer> AgentHostStatusCheckDelay = new ValidatedConfigKey<>("Advanced", Integer.class, "agent.host.status.check.delay.sec", "15",
            "Delay in seconds between host status checks on the agent side", true, ConfigKey.Scope.Global, null, agentHostStatusCheckDelayValidator());
    protected final ConfigKey<String> AliveHostStatuses = new ValidatedConfigKey<>("Advanced", String.class, "alive.host.statuses", "Up,Creating,Connecting,Rebalancing",
            "Comma-separated list of host statuses that are considered alive and do not require agent reconnect. Valid values: Up, Alert, Connecting, Creating, Rebalancing, Down, Disconnected, Removed.",
            false, ConfigKey.Scope.Global, null, AgentManagerImpl::validateAliveHostStatuses);
    protected ConfigKey<Boolean> PerformFullDisconnectOnAgentDisconnectEventBroadcast = new ConfigKey<Boolean>("Advanced", Boolean.class, "agent.disconnect.event.broadcast.perform.full.disconnect", "false",
            "Performs a full host disconnect on AgentDisconnect event broadcast", true);

    /**
     * Set of host statuses that are considered alive and do not require agent reconnect.
     * Initialized once during startup from the configuration.
     */
    private Set<Status> aliveHostStatuses;

    /**
     * Initialize the set of host statuses that are considered alive based on the configuration
     */
    private void initializeAliveHostStatuses() {
        String statusesConfig = AliveHostStatuses.value();
        try {
            aliveHostStatuses = parseAliveHostStatuses(statusesConfig);
            logger.info("Configured alive host statuses: {}", aliveHostStatuses);
        } catch (InvalidParameterValueException e) {
            aliveHostStatuses = Set.of(Status.Up);
            logger.warn("Invalid {} value '{}', using {}: {}", AliveHostStatuses.key(), statusesConfig, aliveHostStatuses, e.getMessage());
        }
    }

    protected static Set<Status> parseAliveHostStatuses(String statusesConfig) {
        if (org.apache.commons.lang3.StringUtils.isBlank(statusesConfig)) {
            throw new InvalidParameterValueException(String.format("alive.host.statuses must list at least one host status; valid values: %s", Arrays.toString(Status.values())));
        }
        Set<Status> statuses = EnumSet.noneOf(Status.class);
        for (String statusName : statusesConfig.trim().split("\\s*,\\s*")) {
            Status status = Arrays.stream(Status.values())
                    .filter(item -> item.name().equalsIgnoreCase(statusName))
                    .findFirst()
                    .orElseThrow(() -> new InvalidParameterValueException(String.format("Invalid host status '%s' in alive.host.statuses; valid values: %s", statusName, Arrays.toString(Status.values()))));
            statuses.add(status);
        }
        return statuses;
    }

    protected static void validateAliveHostStatuses(String value) {
        parseAliveHostStatuses(value);
    }

    @SuppressWarnings("unchecked")
    private static Consumer<Integer> agentHostStatusCheckDelayValidator() {
        // ValidatedConfigKey hands the validator the raw string even for an Integer key
        Consumer<Object> validator = AgentManagerImpl::validateAgentHostStatusCheckDelay;
        return (Consumer<Integer>) (Consumer<?>) validator;
    }

    protected static void validateAgentHostStatusCheckDelay(Object raw) {
        String value = raw == null ? null : String.valueOf(raw).trim();
        int delay;
        try {
            delay = Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new InvalidParameterValueException(String.format("agent.host.status.check.delay.sec must be a positive number of seconds, got '%s'", value));
        }
        if (delay <= 0) {
            throw new InvalidParameterValueException(String.format("agent.host.status.check.delay.sec must be a positive number of seconds, got %d", delay));
        }
    }

    protected static void validateBackoffConfiguration(String value) {
        if (org.apache.commons.lang3.StringUtils.isBlank(value)) {
            throw new InvalidParameterValueException("backoff.configuration must not be empty; expected format key1=value1;key2=value2");
        }
        Map<String, String> params = new HashMap<>();
        for (String entry : value.trim().split("\\s*;\\s*")) {
            String[] keyValue = entry.split("\\s*=\\s*", 2);
            if (keyValue.length != 2 || org.apache.commons.lang3.StringUtils.isAnyBlank(keyValue[0], keyValue[1])) {
                throw new InvalidParameterValueException(String.format("Invalid backoff.configuration entry '%s'; expected format key1=value1;key2=value2", entry));
            }
            params.put(keyValue[0].trim(), keyValue[1].trim());
        }
        BackoffAlgorithm backoff;
        try {
            backoff = BackoffFactory.create(params);
        } catch (IllegalArgumentException e) {
            throw new InvalidParameterValueException("Invalid backoff.configuration: " + e.getMessage());
        }
        Set<String> supportedKeys = new TreeSet<>(backoff.getConfiguration().keySet());
        Set<String> unknownKeys = new TreeSet<>(params.keySet());
        unknownKeys.removeAll(supportedKeys);
        if (!unknownKeys.isEmpty()) {
            throw new InvalidParameterValueException(String.format("Unknown backoff.configuration key(s) %s for %s; supported keys: %s", unknownKeys, backoff.getClass().getName(), supportedKeys));
        }
    }

    /**
     * Get the set of host statuses that are considered alive based on the configuration
     */
    private Set<Status> getAliveHostStatuses() {
        return aliveHostStatuses;
    }

    protected MsCache msCache;

    public static final List<Host.Type> HOST_DOWN_ALERT_UNSUPPORTED_HOST_TYPES = Arrays.asList(
            Host.Type.SecondaryStorage,
            Host.Type.ConsoleProxy
    );

    @Override
    public boolean configure(final String name, final Map<String, Object> params) throws ConfigurationException {

        //TODO: externalize cache configuration
        msCache = new MsCache(_mshostDao, 10, 10);

        logger.info("Ping Timeout is {}.", mgmtServiceConf.getPingTimeout());

        _nodeId = ManagementServerNode.getManagementServerId();
        logger.info("Configuring AgentManagerImpl. management server node id(msid): {}.", _nodeId);

        final long lastPing = (System.currentTimeMillis() >> 10) - mgmtServiceConf.getTimeout();
        _hostDao.markHostsAsDisconnected(_nodeId, lastPing);

        registerForHostEvents(new BehindOnPingListener(), true, true, false);

        registerForHostEvents(new SetHostParamsListener(), true, true, false);

        managementServerMaintenanceManager.registerListener(this);

        final int agentTaskThreads = DirectAgentLoadSize.value();

        _executor = new ThreadPoolExecutor(agentTaskThreads, agentTaskThreads, 60L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), new NamedThreadFactory("AgentTaskPool"));

        maxConcurrentNewAgentConnections = RemoteAgentMaxConcurrentNewConnections.value();

        _connection = new NioServer("AgentManager", Port.value(), Workers.value(),
                this, caService, RemoteAgentSslHandshakeTimeout.value());
        logger.info("Listening on {} with {} workers", Port.value(), Workers.value());

        int directAgentPoolSize = DirectAgentPoolSize.value();
        // executes all agent commands other than cron and ping
        _directAgentExecutor = new ScheduledThreadPoolExecutor(directAgentPoolSize, new NamedThreadFactory("DirectAgent"));
        // executes cron and ping agent commands
        _cronJobExecutor = new ScheduledThreadPoolExecutor(directAgentPoolSize, new NamedThreadFactory("DirectAgentCronJob"));
        logger.debug("Created DirectAgentAttache pool with size: {}.", directAgentPoolSize);
        _directAgentThreadCap = Math.round(directAgentPoolSize * DirectAgentThreadCap.value()) + 1; // add 1 to always make the value > 0

        initializeCommandTimeouts();

        _reconcileCommandsEnabled = ReconcileCommandService.ReconcileCommandsEnabled.value();
        _reconcileCommandInterval = ReconcileCommandService.ReconcileCommandsInterval.value();

        return true;
    }

    @Override
    public Task create(final Task.Type type, final Link link, final byte[] data) {
        return new AgentHandler(type, link, data);
    }

    @Override
    public int getMaxConcurrentNewConnectionsCount() {
        return maxConcurrentNewAgentConnections;
    }

    @Override
    public int getNewConnectionsCount() {
        return newAgentConnections.size();
    }

    @Override
    public void registerNewConnection(SocketAddress address) {
        logger.trace("Adding new agent connection from {}", address);
        try {
            String ipAddress = address instanceof InetSocketAddress ? ((InetSocketAddress) address).getAddress().getHostAddress() : null;
            String msName = ipAddress != null ? msCache.get(ipAddress) : null;
            if (msName != null) {
                logger.info("New connection {} is from Management Server {} ({}), skipping registration",
                        address, ipAddress, msName);
            } else {
                logger.debug("Adding new agent connection ({} of {}) from {}",
                        newAgentConnections.size(), maxConcurrentNewAgentConnections, address);
                newAgentConnections.putIfAbsent(address.toString(), System.currentTimeMillis());
            }
        } catch (Exception e) {
            logger.error("Failed to register new connection {}", address, e);
        }
    }

    @Override
    public void unregisterNewConnection(SocketAddress address) {
        logger.trace("Removing new agent connection ({} of {}) for {}", newAgentConnections.size(), maxConcurrentNewAgentConnections, address);
        newAgentConnections.remove(address.toString());
    }

    @Override
    public int registerForHostEvents(final Listener listener, final boolean connections, final boolean commands, final boolean priority) {
        synchronized (_hostMonitors) {
            _monitorId++;
            if (connections) {
                if (priority) {
                    _hostMonitors.add(0, new Pair<>(_monitorId, listener));
                } else {
                    _hostMonitors.add(new Pair<>(_monitorId, listener));
                }
            }
            if (commands) {
                if (priority) {
                    _cmdMonitors.add(0, new Pair<>(_monitorId, listener));
                } else {
                    _cmdMonitors.add(new Pair<>(_monitorId, listener));
                }
            }
            logger.debug("Registering listener {} with id {}", listener.getClass().getSimpleName(), _monitorId);
            return _monitorId;
        }
    }

    @Override
    public int registerForInitialConnects(final StartupCommandProcessor creator, final boolean priority) {
        synchronized (_hostMonitors) {
            _monitorId++;
            if (priority) {
                _creationMonitors.add(0, new Pair<>(_monitorId, creator));
            } else {
                _creationMonitors.add(new Pair<>(_monitorId, creator));
            }
            return _monitorId;
        }
    }

    @Override
    public void unregisterForHostEvents(final int id) {
        logger.debug("Deregistering {}", id);
        _hostMonitors.remove(id);
    }

    @Override
    public void onManagementServerPreparingForMaintenance() {
        logger.debug("Management server preparing for maintenance");
        if (_connection != null) {
            _connection.block();
        }
    }

    @Override
    public void onManagementServerCancelPreparingForMaintenance() {
        logger.debug("Management server cancel preparing for maintenance");
        if (_connection != null) {
            _connection.unblock();
        }
    }

    @Override
    public void onManagementServerMaintenance() {
        logger.debug("Management server maintenance enabled");
        _monitorExecutor.shutdownNow();
        _cancelledJobsCheckExecutor.shutdownNow();
        newAgentConnectionsMonitor.shutdownNow();
        if (_connection != null) {
            _connection.stop();

            try {
                _connection.cleanUp();
            } catch (final IOException e) {
                logger.warn("Fail to clean up old connection", e);
            }
        }
        _connectExecutor.shutdownNow();
    }

    @Override
    public void onManagementServerCancelMaintenance() {
        logger.debug("Management server maintenance disabled");
        if (_connectExecutor.isShutdown()) {
            initConnectExecutor();
        }
        startDirectlyConnectedHosts(true);
        if (_connection != null) {
            try {
                _connection.start();
            } catch (final NioConnectionException e) {
                logger.error("Error when connecting to the NioServer!", e);
            }
        }

        if (_monitorExecutor.isShutdown()) {
            initAndScheduleMonitorExecutor();
        }
        if (_cancelledJobsCheckExecutor.isShutdown()) {
            initAndScheduleCancelJobExecutor();
        }
        if (newAgentConnectionsMonitor.isShutdown()) {
            initAndScheduleAgentConnectionsMonitor();
        }
    }

    private void initConnectExecutor() {
        _connectExecutor = new ThreadPoolExecutor(100, 500, 60L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), new NamedThreadFactory("AgentConnectTaskPool"));
        // allow core threads to time out even when there are no items in the queue
        _connectExecutor.allowCoreThreadTimeOut(true);
    }

    private void initAndScheduleMonitorExecutor() {
        _monitorExecutor = new ScheduledThreadPoolExecutor(1, new NamedThreadFactory("AgentMonitor"));
        _monitorExecutor.scheduleWithFixedDelay(new MonitorTask(), mgmtServiceConf.getPingInterval(), mgmtServiceConf.getPingInterval(), TimeUnit.SECONDS);
    }

    private void initAndScheduleCancelJobExecutor() {
        _cancelledJobsCheckExecutor = new ScheduledThreadPoolExecutor(1, new NamedThreadFactory("CancelledJobsCheck"));
        _cancelledJobsCheckExecutor.scheduleWithFixedDelay(new CancelledJobsCheckTask(), CancelledJobInterval.value(), CancelledJobInterval.value(), TimeUnit.SECONDS);
    }

    private void initAndScheduleAgentConnectionsMonitor() {
        final int cleanupTimeInSecs = Wait.value();
        newAgentConnectionsMonitor = Executors.newScheduledThreadPool(1, new NamedThreadFactory("NewAgentConnectionsMonitor"));
        newAgentConnectionsMonitor.scheduleAtFixedRate(new AgentNewConnectionsMonitorTask(), cleanupTimeInSecs, cleanupTimeInSecs, TimeUnit.SECONDS);
    }

    private AgentConnectStatusAnswer handleAgentConnectStatusCommand(AgentAttache attache, AgentConnectStatusCommand cmd) {
        HostVO hostVo = _hostDao.findById(attache.getId());
        if (hostVo == null) {
            String details = String.format("Unable to find Host in DB with id %s for AgentConnectStatusCommand hostId=%s guid=%s name=%s",
                    attache.getId(), cmd.getHostId(), cmd.getHostGuid(), cmd.getHostName());
            return new AgentConnectStatusAnswer(cmd, false, details);
        }
        return getConnectStatusAnswer(hostVo, cmd);
    }

    private AgentConnectStatusAnswer getConnectStatusAnswer(HostVO hostVo, AgentConnectStatusCommand cmd) {
        long hostId = hostVo.getId();
        String hostName = hostVo.getName();
        String lockName = getHostJoinLockName(hostId);
        Status status = hostVo.getStatus();
        try {
            boolean lockAvailable = GlobalLock.isLockAvailable(lockName);
            String details = String.format("Global lock %s is %s present for %s", lockName, lockAvailable ? "" : " not",
                    hostName);
            logger.debug(details);
            return getAgentConnectStatusAnswer(cmd, lockName, hostName, lockAvailable, status, details);
        } catch (RuntimeException e) {
            String msg = String.format("Failed to check global lock %s presence for %s: %s", lockName, hostName,
                    e.getMessage());
            logger.warn(msg, e);
            return new AgentConnectStatusAnswer(cmd, false, msg);
        }
    }

    /**
     * Returns {@link AgentConnectStatusAnswer}.
     */
    private AgentConnectStatusAnswer getAgentConnectStatusAnswer(AgentConnectStatusCommand cmd,
                                                                 String lockName, String hostName,
                                                                 boolean lockAvailable,
                                                                 Status status,
                                                                 String details) {
        logger.debug("Checking whether global lock {} is present for {}", lockName, hostName);
        AgentConnectStatusAnswer answer = new AgentConnectStatusAnswer(cmd, true, details);
        answer.setLockAvailable(lockAvailable);
        answer.setHostStatus(status);
        return answer;
    }

    public void handleCommands(final AgentAttache attache, final long sequence, final Command[] cmds) {
        for (final Pair<Integer, Listener> listener : _cmdMonitors) {
            final boolean processed = listener.second().processCommands(attache.getId(), sequence, cmds);
            logger.trace("SeqA {}-{}: {} by {}", attache.getId(), sequence, (processed ? "processed" : "not processed"), listener.getClass());
        }
    }

    public void notifyAnswersToMonitors(final long agentId, final long seq, final Answer[] answers) {
        for (final Pair<Integer, Listener> listener : _cmdMonitors) {
            listener.second().processAnswers(agentId, seq, answers);
        }
    }

    public AgentAttache findAttache(final long hostId) {
        AgentAttache attache;
        synchronized (_agents) {
            attache = _agents.get(hostId);
        }
        return attache;
    }

    @Override
    public Answer sendTo(final Long dcId, final HypervisorType type, final Command cmd) {
        final List<ClusterVO> clusters = _clusterDao.listByDcHyType(dcId, type.toString());
        int retry = 0;
        for (final ClusterVO cluster : clusters) {
            final List<HostVO> hosts = _resourceMgr.listAllUpAndEnabledHosts(Host.Type.Routing, cluster.getId(), null, dcId);
            for (final HostVO host : hosts) {
                retry++;
                if (retry > _retry) {
                    return null;
                }
                Answer answer = null;
                try {
                    final long targetHostId = _hvGuruMgr.getGuruProcessedCommandTargetHost(host.getId(), cmd, host.getHypervisorType());
                    answer = easySend(targetHostId, cmd);
                } catch (final OperationCancelledException e) {
                    throw e;
                } catch (final Exception e) {
                    String errorMsg = String.format("Error sending command %s to host %s, due to %s", cmd.getClass().getName(),
                            host, e.getLocalizedMessage());
                    logger.error(errorMsg);
                    logger.debug(errorMsg, e);
                }
                if (answer != null) {
                    return answer;
                }
            }
        }
        return null;
    }

    @Override
    public Answer send(final Long hostId, final Command cmd) throws AgentUnavailableException, OperationTimedoutException {
        final Commands cmds = new Commands(Command.OnError.Stop);
        cmds.addCommand(cmd);
        send(hostId, cmds, cmd.getWait());
        final Answer[] answers = cmds.getAnswers();
        if (answers != null) {
            if (answers[0] instanceof UnsupportedAnswer) {
                logger.warn("Unsupported Command: {}", answers[0].getDetails());
            }
            return answers[0];
        }

        return null;
    }

    @DB
    protected boolean noDbTxn() {
        final TransactionLegacy txn = TransactionLegacy.currentTxn();
        return !txn.dbTxnStarted();
    }

    private static void tagCommand(final Command cmd) {
        final AsyncJobExecutionContext context = AsyncJobExecutionContext.getCurrent();
        if (context != null && context.getJob() != null) {
            final AsyncJob job = context.getJob();

            if (job.getRelated() != null && !job.getRelated().isEmpty()) {
                cmd.setContextParam("job", "job-" + job.getRelated() + "/" + "job-" + job.getId());
            } else {
                cmd.setContextParam("job", "job-" + job.getId());
            }
        }
        ThreadContextCommandUtil.setContextInCommand(cmd);
    }

    /**
     * @param commands object container of commands
     * @return array of commands
     */
    private Command[] checkForCommandsAndTag(final Commands commands) {
        final Command[] cmds = commands.toCommands();

        assert cmds.length > 0 : "Ask yourself this about a hundred times.  Why am I  sending zero length commands?";

        setEmptyAnswers(commands, cmds);

        for (final Command cmd : cmds) {
            tagCommand(cmd);
        }
        return cmds;
    }

    /**
     * @param commands object container of commands
     * @param cmds array of commands
     */
    private void setEmptyAnswers(final Commands commands, final Command[] cmds) {
        if (cmds.length == 0) {
            commands.setAnswers(new Answer[0]);
        }
    }

    protected int getTimeout(final Commands commands, int timeout) {
        int result;
        if (timeout > 0) {
            result = timeout;
        } else {
            result = Wait.value();
        }

        int granularTimeout = getTimeoutFromGranularWaitTime(commands);
        return (granularTimeout > 0) ? granularTimeout : result;
    }

    protected int getTimeoutFromGranularWaitTime(final Commands commands) {
        int maxWait = 0;
        if (MapUtils.isNotEmpty(_commandTimeouts)) {
            for (final Command cmd : commands) {
                String simpleCommandName = cmd.getClass().getSimpleName();
                Integer commandTimeout = _commandTimeouts.get(simpleCommandName);
                if (commandTimeout != null && commandTimeout > maxWait) {
                    maxWait = commandTimeout;
                }
            }
        }

        return maxWait;
    }

    private void initializeCommandTimeouts() {
        String commandWaits = GranularWaitTimeForCommands.value().trim();
        if (StringUtils.isNotEmpty(commandWaits)) {
            _commandTimeouts = getCommandTimeoutsMap(commandWaits);
            logger.info("Timeouts for management server internal commands successfully initialized from global setting commands.timeout: {}", _commandTimeouts);
        }
    }

    private Map<String, Integer> getCommandTimeoutsMap(String commandWaits) {
        String[] commandPairs = commandWaits.split(",");
        Map<String, Integer> commandTimeouts = new HashMap<>();

        for (String commandPair : commandPairs) {
            String[] parts = commandPair.trim().split("=");
            if (parts.length == 2) {
                try {
                    String commandName = parts[0].trim();
                    int commandTimeout = Integer.parseInt(parts[1].trim());
                    commandTimeouts.put(commandName, commandTimeout);
                } catch (NumberFormatException e) {
                    logger.error("Initialising the timeouts using commands.timeout: {} for management server internal commands failed with error {}", commandPair, e.getMessage());
                }
            } else {
                logger.error("Error initialising the timeouts for management server internal commands. Invalid format in commands.timeout: {}", commandPair);
            }
        }
        return commandTimeouts;
    }

    @Override
    public Answer[] send(final Long hostId, final Commands commands, int timeout) throws AgentUnavailableException, OperationTimedoutException {
        assert hostId != null : "Who's not checking the agent id before sending?  ... (finger wagging)";
        if (hostId == null) {
            throw new AgentUnavailableException(-1);
        }

        final Long jobId = getAsyncJobId();
        if (refusesCommandsOf(jobId)) {
            logger.info("Not sending commands {} to host {}: job-{} was cancelled", commands, hostId, jobId);
            throw OperationCancelledException.updateCmdsNotSent(commands.toCommands(), hostId, jobId);
        }

        int wait = getTimeout(commands, timeout);
        logger.debug("Wait time setting on {} is {} seconds", commands, wait);
        for (Command cmd : commands) {
            String simpleCommandName = cmd.getClass().getSimpleName();
            Integer commandTimeout = _commandTimeouts.get(simpleCommandName);
            if (commandTimeout != null) {
                cmd.setWait(wait);
            }
        }

        if (CheckTxnBeforeSending.value()) {
            if (!noDbTxn()) {
                throw new CloudRuntimeException("We do not allow transactions to be wrapped around commands sent to be executed on remote agents.  "
                        + "We cannot predict how long it takes a command to complete.  " + "The transaction may be rolled back because the connection took too long.");
            }
        } else {
            assert noDbTxn() : "I know, I know.  Why are we so strict as to not allow txn across an agent call?  ...  Why are we so cruel ... Why are we such a dictator .... Too bad... Sorry...but NO AGENT COMMANDS WRAPPED WITHIN DB TRANSACTIONS!";
        }

        final Command[] cmds = checkForCommandsAndTag(commands);

        //check what agent is returned.
        final AgentAttache agent = getAttache(hostId);
        if (agent == null || agent.isClosed()) {
            throw new AgentUnavailableException("agent not logged into this management server", hostId);
        }

        final Request req = new Request(hostId, agent.getName(), _nodeId, cmds, commands.stopOnError(), true);
        req.setSequence(agent.getNextSequence());
        final Pair<Long, Long> inFlight = new Pair<>(hostId, req.getSequence());
        if (jobId != null) {
            _jobToHostIdAndReqSequenceMap.computeIfAbsent(jobId, k -> ConcurrentHashMap.newKeySet()).add(inFlight);
        }

        try {
            reconcileCommandService.persistReconcileCommands(hostId, req.getSequence(), cmds);

            final Answer[] answers = agent.send(req, wait);

            reconcileCommandService.processAnswers(req.getSequence(), cmds, answers);

            notifyAnswersToMonitors(hostId, req.getSequence(), answers);
            commands.setAnswers(answers);
            return answers;
        } finally {
            if (jobId != null) {
                _jobToHostIdAndReqSequenceMap.computeIfPresent(jobId, (k, v) -> {
                    v.remove(inFlight);
                    return v.isEmpty() ? null : v;
                });
            }
        }
    }

    protected Status investigate(final AgentAttache agent) {
        final Long hostId = agent.getId();
        final HostVO host = _hostDao.findById(hostId);
        if (host == null || host.getType() == null || host.getType().isVirtual()) {
            return Status.Alert;
        }
        logger.debug("Checking if agent ({}) is alive", host);
        final Answer answer = easySend(hostId, new CheckHealthCommand());
        if (answer != null && answer.getResult()) {
            final Status status = Status.Up;
            logger.debug("Agent ({}) responded to checkHealthCommand, reporting that agent is {}", host, status);
            return status;
        }
        return _haMgr.investigate(hostId);
    }

    protected AgentAttache getAttache(final Long hostId) throws AgentUnavailableException {
        if (hostId == null) {
            return null;
        }
        final AgentAttache agent = findAttache(hostId.longValue());
        if (agent == null) {
            logger.debug("Unable to find agent for {}", hostId);
            throw new AgentUnavailableException("Unable to find agent ", hostId);
        }

        return agent;
    }

    @Override
    public long send(final Long hostId, final Commands commands, final Listener listener) throws AgentUnavailableException {
        final AgentAttache agent = getAttache(hostId);
        if (agent.isClosed()) {
            throw new AgentUnavailableException("Agent is closed", agent.getId());
        }

        final Command[] cmds = checkForCommandsAndTag(commands);

        final Request req = new Request(hostId, agent.getName(), _nodeId, cmds, commands.stopOnError(), true);
        req.setSequence(agent.getNextSequence());

        agent.send(req, listener);
        return req.getSequence();
    }

    /**
     * Remove and disconnect agent.
     *
     * @param attache   agent connection attache
     * @param nextState agent state
     */
    public void removeAgent(final AgentAttache attache, final Status nextState) {
        if (attache == null) {
            return;
        }
        final long hostId = attache.getId();
        String hostName = attache.getName();
        String hostUuid = attache.getUuid();
        Profiler processProfiler = new Profiler();
        processProfiler.start();
        logger.debug("Process disconnect for host: {} ({})", hostName, hostUuid);

        /* Remove from ping map first before processing other monitors. This is to ensure we do not submit
        same disconnects multiple times in scenarios when system is overloaded and when a particular
        monitor's process disconnect takes too much time.
        */
        _pingMap.remove(hostId);
        logger.debug("Removed agent attache from ping map to prevent multiple disconnects: {}", attache);

        try {
            processAgentDisconnect(attache, nextState, hostName, hostUuid, hostId);
            // then remove agent
        } finally {
            if (logger.isDebugEnabled()) {
                logger.debug("Remove Agent : {}", attache);
            }
            processProfiler.stop();
            long processDurationSec = processProfiler.getDurationInMillis() / 1000;
            logger.debug("Finished process disconnect for host: {} ({}) duration, s: {}", hostName, hostUuid, processDurationSec);

            AgentAttache removed = removeAgent(hostId, attache);
            if (removed != null) {
                removed.disconnect(nextState);
            }
        }
    }

    private void processAgentDisconnect(AgentAttache attache, Status nextState, String hostName, String hostUuid, long hostId) {
        // first try to disconnect everything
        int monitorsSize = _hostMonitors.size();
        for (int monitorIndex = 0; monitorIndex < monitorsSize; monitorIndex++) {
            Profiler monitorProfiler = new Profiler();
            Pair<Integer, Listener> monitor = _hostMonitors.get(monitorIndex);
            Listener listener = monitor.second();
            String monitorClassName = listener.getClass().getSimpleName();
            try {
                monitorProfiler.start();
                logger.debug("Process disconnect for host: {} ({}) listener: {} ({} of {})",
                        hostName, hostUuid, monitorClassName, monitorIndex, monitorsSize);
                monitor.second().processDisconnect(hostId, attache.getUuid(), attache.getName(), nextState);
            } finally {
                monitorProfiler.stop();
                long monitorDurationSec = monitorProfiler.getDurationInMillis() / 1000;
                logger.debug("Finished process disconnect for host: {} ({}) listener: {} ({} of {}) duration, s: {}",
                        hostName, hostUuid, monitorClassName, monitorIndex, monitorsSize, monitorDurationSec);
            }
        }
    }

    /**
     * Remove agent from the agents cache but does not perform disconnect.
     *
     * @param hostId  agent host id
     * @param attache agent connection attache
     * @return removed agent connection attache
     */
    protected AgentAttache removeAgent(long hostId, AgentAttache attache) {
        AgentAttache removed;
        synchronized (_agents) {
            removed = _agents.remove(hostId);
            if (removed != null && removed != attache) {
                logger.debug("Agent for host {} is created when it is being disconnected", attache);
                _agents.put(hostId, removed);
                removed = attache;
            }
        }
        return removed;
    }

    @Override
    public void notifyMonitorsOfNewlyAddedHost(long hostId) {
        for (final Pair<Integer, Listener> monitor : _hostMonitors) {
            logger.debug("Sending host added to listener: {}", monitor.second().getClass().getSimpleName());

            monitor.second().processHostAdded(hostId);
        }
    }

    protected AgentAttache notifyMonitorsOfConnection(final AgentAttache attache, final StartupCommand[] cmds, final boolean forRebalance) throws ConnectionException {
        final long hostId = attache.getId();
        final HostVO host = _hostDao.findById(hostId);
        Optional<HostVO> hostOpt = Optional.ofNullable(host);
        String hostName = hostOpt.map(HostVO::getName).orElse(null);
        String hostUuid = hostOpt.map(HostVO::getUuid).orElse(null);
        boolean processSuccessful;
        Profiler processProfiler = new Profiler();
        processProfiler.start();
        logger.debug("Process connect for host: {} ({}) for rebalance: {}", hostName, hostUuid, forRebalance);
        try {
            processSuccessful = performProcessConnect(attache, cmds, forRebalance, hostName, hostUuid, host);
        } finally {
            processProfiler.stop();
            long processDurationSec = processProfiler.getDurationInMillis() / 1000;
            logger.debug("Finished process connect for host: {} ({}) for rebalance: {} duration, s: {}",
                    hostName, hostUuid, forRebalance, processDurationSec);
        }
        if (processSuccessful) {
            sendReadyCommand(attache, host, hostId);

            agentStatusTransitTo(host, Event.Ready, _nodeId);
            attache.ready();
        }
        return attache;
    }

    /**
     * @return true if commands successfully completed
     */
    private boolean performProcessConnect(AgentAttache attache, StartupCommand[] cmds, boolean forRebalance, String hostName, String hostUuid, HostVO host) throws ConnectionException {
        int monitorsSize = _hostMonitors.size();
        boolean processSuccessful = true;
        for (int monitorIndex = 0; monitorIndex < monitorsSize && processSuccessful; monitorIndex++) {
            Pair<Integer, Listener> monitor = _hostMonitors.get(monitorIndex);
            Listener listener = monitor.second();
            String monitorClassName = listener.getClass().getSimpleName();
            Profiler monitorProfiler = new Profiler();
            logger.debug("Process connect for host: {} ({}) listener {} ({} of {}) for rebalance: {}",
                    hostName, hostUuid, monitorClassName, monitorIndex, monitorsSize, forRebalance);
            try {
                monitorProfiler.start();
                processSuccessful = performProcessConnect(attache, cmds, forRebalance, hostName, hostUuid, monitorClassName, listener, host);
            } finally {
                monitorProfiler.stop();
                long monitorDurationSec = monitorProfiler.getDurationInMillis() / 1000;
                logger.debug("Finished process connect for host: {} ({}) listener: {} ({} of {}) for rebalance: {} duration, s: {}",
                        hostName, hostUuid, monitorClassName, monitorIndex, monitorsSize, forRebalance, monitorDurationSec);
            }
        }
        return processSuccessful;
    }

    /**
     * @return true if commands successfully completed
     */
    private boolean performProcessConnect(AgentAttache attache, StartupCommand[] cmds, boolean forRebalance, String hostName, String hostUuid, String monitorClassName, Listener listener, HostVO host) throws ConnectionException {
        boolean processSuccessful = true;
        int commandsSize = cmds.length;
        for (int commandIndex = 0; commandIndex < commandsSize && processSuccessful; commandIndex++) {
            StartupCommand command = cmds[commandIndex];
            String commandClassName = command.getClass().getSimpleName();
            boolean connTransferred = command.isConnectionTransferred();
            long processStart = System.currentTimeMillis();
            try {
                logger.debug("Process command: {} ({} of {}) in connect for host: {} ({}) listener: {} for rebalance: {} connection transferred: {}",
                        commandClassName, commandIndex, commandsSize, hostName, hostUuid, monitorClassName, forRebalance, connTransferred);
                listener.processConnect(host, command, forRebalance);
            } catch (Exception e) {
                handleConnectionException(attache, e, processStart, host, monitorClassName);
                processSuccessful = false;
            } finally {
                long commandDurationSec = (System.currentTimeMillis() - processStart) / 1000;
                logger.debug("Finished processing command: {} ({} of {}) in connect for host: {} ({}) listener: {} for rebalance: {} connection transferred: {} duration, s: {}",
                        commandClassName, commandIndex, commandsSize, hostName, hostUuid, monitorClassName, forRebalance, connTransferred, commandDurationSec);
            }
        }
        return processSuccessful;
    }

    private void handleConnectionException(AgentAttache attache, Exception e, long processStart, HostVO host, String monitorClassName) throws ConnectionException {
        long processDurationMs = System.currentTimeMillis() - processStart;
        StringBuilder summaryBuilder = getSummaryMsgBuilder("Failed to connect Host",
                EventTypes.EVENT_HOST_RECONNECT, host.getUuid(), host.getName(), null,
                e.getMessage(), monitorClassName, processDurationMs);
        logger.fatal(summaryBuilder.toString(), e);

        // add alert to the Host here
        if (e instanceof ConnectionException) {
            ConnectionException ce = (ConnectionException) e;
            if (ce.isSetupError()) {
                logger.warn("Monitor {} says there is an error in the connect process for {} due to {}",
                        monitorClassName, host, e.getMessage());
                handleDisconnectWithoutInvestigation(attache, Event.AgentDisconnected, true, true);
                throw ce;
            } else {
                logger.info("Monitor {} says not to continue the connect process for {} due to {}",
                        monitorClassName, host, e.getMessage());
                handleDisconnectWithoutInvestigation(attache, Event.ShutdownRequested, true, true);
            }
        } else if (e instanceof HypervisorVersionChangedException) {
            handleDisconnectWithoutInvestigation(attache, Event.ShutdownRequested, true, true);
            throw new CloudRuntimeException(String.format("Unable to connect %s", attache), e);
        } else {
            logger.error("Monitor {} says there is an error in the connect process for {} due to {}",
                    monitorClassName, host, e.getMessage(), e);
            handleDisconnectWithoutInvestigation(attache, Event.AgentDisconnected, true, true);
            throw new CloudRuntimeException(String.format("Unable to connect %s", attache), e);
        }
    }

    private void sendReadyCommand(AgentAttache attache, HostVO host, long hostId) {
        ReadyCommand ready = new ReadyCommand(host, NumbersUtil.enableHumanReadableSizes);
        ready.setWait(ReadyCommandWait.value());
        final Answer answer = easySend(hostId, ready);
        if (answer == null || !answer.getResult()) {
            // this is tricky part for secondary storage
            // make it as disconnected, wait for secondary storage VM to be up
            // return the attache instead of null, even it is disconnected
            handleDisconnectWithoutInvestigation(attache, Event.AgentDisconnected, true, true);
        }
        if (answer instanceof ReadyAnswer) {
            ReadyAnswer readyAnswer = (ReadyAnswer)answer;
            Map<String, String> detailsMap = readyAnswer.getDetailsMap();
            if (detailsMap != null) {
                _hostDao.loadDetails(host);
                if (host.getDetails() == null) {
                    host.setDetails(new HashMap<>());
                }
                String uefiEnabled = detailsMap.get(Host.HOST_UEFI_ENABLE);
                String diskOnlyVmSnapshotNvramSupport = detailsMap.get(Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM);
                String virtv2vVersion = detailsMap.get(Host.HOST_VIRTV2V_VERSION);
                String ovftoolVersion = detailsMap.get(Host.HOST_OVFTOOL_VERSION);
                String vddkSupport = detailsMap.get(Host.HOST_VDDK_SUPPORT);
                String vddkLibDir = detailsMap.get(Host.HOST_VDDK_LIB_DIR);
                String vddkVersion = detailsMap.get(Host.HOST_VDDK_VERSION);
                String vlanFilteringEnabled = detailsMap.get(Host.HOST_VLAN_FILTERING_ENABLED);
                String guestBridgeStpEnabled = detailsMap.get(Host.HOST_GUEST_BRIDGE_STP_ENABLED);
                String vlanTrunkXmlSupported = detailsMap.get(Host.HOST_VLAN_TRUNK_XML_SUPPORTED);
                String vmwareCbtSupport = detailsMap.get(Host.HOST_VDDK_BLOCKCOPY_SUPPORT);
                String vmwareCbtInPlaceFinalizationSupport = detailsMap.get(Host.HOST_VDDK_BLOCKCOPY_INPLACE_FINALIZATION_SUPPORT);
                String vmwareCbtRbdSupport = detailsMap.get(Host.HOST_VDDK_BLOCKCOPY_RBD_SUPPORT);
                String qemuImgVersion = detailsMap.get(Host.HOST_QEMU_IMG_VERSION);
                String qemuNbdVersion = detailsMap.get(Host.HOST_QEMU_NBD_VERSION);
                String qemuIoVersion = detailsMap.get(Host.HOST_QEMU_IO_VERSION);
                String virtV2vInPlaceVersion = detailsMap.get(Host.HOST_VIRTV2V_INPLACE_VERSION);
                String virtv2vInPlaceSupport = detailsMap.get(Host.HOST_VIRTV2V_INPLACE_SUPPORT);
                String qemuImgRbdSupport = detailsMap.get(Host.HOST_QEMU_RBD_SUPPORT);
                String vddkRbdDirectImportSupport = detailsMap.get(Host.HOST_VDDK_RBD_DIRECT_IMPORT_SUPPORT);
                logger.debug("Got HOST_UEFI_ENABLE [{}] for host [{}]:", uefiEnabled, host);
                if (ObjectUtils.anyNotNull(uefiEnabled, diskOnlyVmSnapshotNvramSupport, virtv2vVersion, ovftoolVersion, vddkSupport, vddkLibDir, vddkVersion,
                        vlanFilteringEnabled, guestBridgeStpEnabled, vlanTrunkXmlSupported,
                        vmwareCbtSupport, vmwareCbtInPlaceFinalizationSupport, vmwareCbtRbdSupport, qemuImgVersion, qemuNbdVersion, qemuIoVersion, virtV2vInPlaceVersion,
                        virtv2vInPlaceSupport, qemuImgRbdSupport, vddkRbdDirectImportSupport)) {
                    _hostDao.loadDetails(host);
                    boolean updateNeeded = false;
                    if (syncBooleanHostCapability(host, Host.HOST_UEFI_ENABLE, uefiEnabled)) {
                        updateNeeded = true;
                    }
                    if (syncBooleanHostCapability(host, Host.HOST_KVM_DISK_ONLY_VM_SNAPSHOT_NVRAM, diskOnlyVmSnapshotNvramSupport)) {
                        updateNeeded = true;
                    }
                    if (StringUtils.isNotBlank(virtv2vVersion) && !virtv2vVersion.equals(host.getDetails().get(Host.HOST_VIRTV2V_VERSION))) {
                        host.getDetails().put(Host.HOST_VIRTV2V_VERSION, virtv2vVersion);
                        updateNeeded = true;
                    }
                    if (StringUtils.isNotBlank(ovftoolVersion) && !ovftoolVersion.equals(host.getDetails().get(Host.HOST_OVFTOOL_VERSION))) {
                        host.getDetails().put(Host.HOST_OVFTOOL_VERSION, ovftoolVersion);
                        updateNeeded = true;
                    }
                    if (StringUtils.isNotBlank(vddkSupport) && !vddkSupport.equals(host.getDetails().get(Host.HOST_VDDK_SUPPORT))) {
                        host.getDetails().put(Host.HOST_VDDK_SUPPORT, vddkSupport);
                        updateNeeded = true;
                    }
                    if (syncBooleanHostCapability(host, Host.HOST_VLAN_FILTERING_ENABLED, vlanFilteringEnabled)) {
                        updateNeeded = true;
                    }
                    if (syncBooleanHostCapability(host, Host.HOST_GUEST_BRIDGE_STP_ENABLED, guestBridgeStpEnabled)) {
                        updateNeeded = true;
                    }
                    if (syncBooleanHostCapability(host, Host.HOST_VLAN_TRUNK_XML_SUPPORTED, vlanTrunkXmlSupported)) {
                        updateNeeded = true;
                    }
                    if (!StringUtils.defaultString(vddkLibDir).equals(StringUtils.defaultString(host.getDetails().get(Host.HOST_VDDK_LIB_DIR)))) {
                        if (StringUtils.isBlank(vddkLibDir)) {
                            host.getDetails().remove(Host.HOST_VDDK_LIB_DIR);
                        } else {
                            host.getDetails().put(Host.HOST_VDDK_LIB_DIR, vddkLibDir);
                        }
                        updateNeeded = true;
                    }
                    if (!StringUtils.defaultString(vddkVersion).equals(StringUtils.defaultString(host.getDetails().get(Host.HOST_VDDK_VERSION)))) {
                        if (StringUtils.isBlank(vddkVersion)) {
                            host.getDetails().remove(Host.HOST_VDDK_VERSION);
                        } else {
                            host.getDetails().put(Host.HOST_VDDK_VERSION, vddkVersion);
                        }
                        updateNeeded = true;
                    }
                    if (StringUtils.isNotBlank(vmwareCbtSupport) && !vmwareCbtSupport.equals(host.getDetails().get(Host.HOST_VDDK_BLOCKCOPY_SUPPORT))) {
                        host.getDetails().put(Host.HOST_VDDK_BLOCKCOPY_SUPPORT, vmwareCbtSupport);
                        updateNeeded = true;
                    }
                    if (StringUtils.isNotBlank(vmwareCbtInPlaceFinalizationSupport) &&
                            !vmwareCbtInPlaceFinalizationSupport.equals(host.getDetails().get(Host.HOST_VDDK_BLOCKCOPY_INPLACE_FINALIZATION_SUPPORT))) {
                        host.getDetails().put(Host.HOST_VDDK_BLOCKCOPY_INPLACE_FINALIZATION_SUPPORT, vmwareCbtInPlaceFinalizationSupport);
                        updateNeeded = true;
                    }
                    if (StringUtils.isNotBlank(vmwareCbtRbdSupport) &&
                            !vmwareCbtRbdSupport.equals(host.getDetails().get(Host.HOST_VDDK_BLOCKCOPY_RBD_SUPPORT))) {
                        host.getDetails().put(Host.HOST_VDDK_BLOCKCOPY_RBD_SUPPORT, vmwareCbtRbdSupport);
                        updateNeeded = true;
                    }
                    if (!StringUtils.defaultString(qemuImgVersion).equals(StringUtils.defaultString(host.getDetails().get(Host.HOST_QEMU_IMG_VERSION)))) {
                        if (StringUtils.isBlank(qemuImgVersion)) {
                            host.getDetails().remove(Host.HOST_QEMU_IMG_VERSION);
                        } else {
                            host.getDetails().put(Host.HOST_QEMU_IMG_VERSION, qemuImgVersion);
                        }
                        updateNeeded = true;
                    }
                    if (!StringUtils.defaultString(qemuNbdVersion).equals(StringUtils.defaultString(host.getDetails().get(Host.HOST_QEMU_NBD_VERSION)))) {
                        if (StringUtils.isBlank(qemuNbdVersion)) {
                            host.getDetails().remove(Host.HOST_QEMU_NBD_VERSION);
                        } else {
                            host.getDetails().put(Host.HOST_QEMU_NBD_VERSION, qemuNbdVersion);
                        }
                        updateNeeded = true;
                    }
                    if (!StringUtils.defaultString(qemuIoVersion).equals(StringUtils.defaultString(host.getDetails().get(Host.HOST_QEMU_IO_VERSION)))) {
                        if (StringUtils.isBlank(qemuIoVersion)) {
                            host.getDetails().remove(Host.HOST_QEMU_IO_VERSION);
                        } else {
                            host.getDetails().put(Host.HOST_QEMU_IO_VERSION, qemuIoVersion);
                        }
                        updateNeeded = true;
                    }
                    if (!StringUtils.defaultString(virtV2vInPlaceVersion).equals(StringUtils.defaultString(host.getDetails().get(Host.HOST_VIRTV2V_INPLACE_VERSION)))) {
                        if (StringUtils.isBlank(virtV2vInPlaceVersion)) {
                            host.getDetails().remove(Host.HOST_VIRTV2V_INPLACE_VERSION);
                        } else {
                            host.getDetails().put(Host.HOST_VIRTV2V_INPLACE_VERSION, virtV2vInPlaceVersion);
                        }
                        updateNeeded = true;
                    }
                    if (StringUtils.isNotBlank(virtv2vInPlaceSupport) && !virtv2vInPlaceSupport.equals(host.getDetails().get(Host.HOST_VIRTV2V_INPLACE_SUPPORT))) {
                        host.getDetails().put(Host.HOST_VIRTV2V_INPLACE_SUPPORT, virtv2vInPlaceSupport);
                        updateNeeded = true;
                    }
                    if (StringUtils.isNotBlank(qemuImgRbdSupport) && !qemuImgRbdSupport.equals(host.getDetails().get(Host.HOST_QEMU_RBD_SUPPORT))) {
                        host.getDetails().put(Host.HOST_QEMU_RBD_SUPPORT, qemuImgRbdSupport);
                        updateNeeded = true;
                    }
                    if (StringUtils.isNotBlank(vddkRbdDirectImportSupport) && !vddkRbdDirectImportSupport.equals(host.getDetails().get(Host.HOST_VDDK_RBD_DIRECT_IMPORT_SUPPORT))) {
                        host.getDetails().put(Host.HOST_VDDK_RBD_DIRECT_IMPORT_SUPPORT, vddkRbdDirectImportSupport);
                        updateNeeded = true;
                    }
                    if (updateNeeded) {
                        _hostDao.saveDetails(host);
                    }
                }
            }
        }
    }

    protected boolean syncBooleanHostCapability(HostVO host, String capabilityName, String advertisedValue) {
        if (StringUtils.isNotBlank(advertisedValue)) {
            if (!advertisedValue.equals(host.getDetails().get(capabilityName))) {
                host.getDetails().put(capabilityName, advertisedValue);
                return true;
            }
            return false;
        }

        if (host.getDetails().containsKey(capabilityName)) {
            host.getDetails().remove(capabilityName);
            DetailVO hostDetail = _hostDetailsDao.findDetail(host.getId(), capabilityName);
            if (hostDetail != null) {
                _hostDetailsDao.remove(hostDetail.getId());
            }
            return true;
        }
        return false;
    }

    @Override
    public boolean start() {
        ManagementServerHostVO msHost = _mshostDao.findByMsid(_nodeId);
        if (msHost != null && (ManagementServerHost.State.Maintenance.equals(msHost.getState()) || ManagementServerHost.State.PreparingForMaintenance.equals(msHost.getState()))) {
            _monitorExecutor.shutdownNow();
            _cancelledJobsCheckExecutor.shutdownNow();
            newAgentConnectionsMonitor.shutdownNow();
            return true;
        }

        initConnectExecutor();
        initializeAliveHostStatuses();
        startDirectlyConnectedHosts(false);

        if (_connection != null) {
            try {
                _connection.start();
            } catch (final NioConnectionException e) {
                logger.error("Error when connecting to the NioServer!", e);
            }
        }

        initAndScheduleMonitorExecutor();
        initAndScheduleCancelJobExecutor();
        initAndScheduleAgentConnectionsMonitor();
        return true;
    }

    public void startDirectlyConnectedHosts(final boolean forRebalance) {
        final List<HostVO> hosts = _resourceMgr.findDirectlyConnectedHosts();
        for (final HostVO host : hosts) {
            loadDirectlyConnectedHost(host, forRebalance);
        }
    }

    private ServerResource loadResourcesWithoutHypervisor(final HostVO host) {
        final String resourceName = host.getResource();
        ServerResource resource = null;
        try {
            final Class<?> clazz = Class.forName(resourceName);
            final Constructor<?> constructor = clazz.getConstructor();
            resource = (ServerResource)constructor.newInstance();
        } catch (final ClassNotFoundException e) {
            logger.warn("Unable to find class {}", host.getResource(), e);
        } catch (final InstantiationException e) {
            logger.warn("Unable to instantiate class {}", host.getResource(), e);
        } catch (final IllegalAccessException e) {
            logger.warn("Illegal access {}", host.getResource(), e);
        } catch (final SecurityException e) {
            logger.warn("Security error on {}", host.getResource(), e);
        } catch (final NoSuchMethodException e) {
            logger.warn("NoSuchMethodException error on {}", host.getResource(), e);
        } catch (final IllegalArgumentException e) {
            logger.warn("IllegalArgumentException error on {}", host.getResource(), e);
        } catch (final InvocationTargetException e) {
            logger.warn("InvocationTargetException error on {}", host.getResource(), e);
        }

        if (resource != null) {
            _hostDao.loadDetails(host);

            final HashMap<String, Object> params = new HashMap<>(host.getDetails().size() + 5);
            params.putAll(host.getDetails());

            params.put("guid", host.getGuid());
            params.put("zone", Long.toString(host.getDataCenterId()));
            if (host.getPodId() != null) {
                params.put("pod", Long.toString(host.getPodId()));
            }
            if (host.getClusterId() != null) {
                params.put("cluster", Long.toString(host.getClusterId()));
                String guid;
                final ClusterVO cluster = _clusterDao.findById(host.getClusterId());
                if (cluster.getGuid() == null) {
                    guid = host.getDetail("pool");
                } else {
                    guid = cluster.getGuid();
                }
                if (guid != null && !guid.isEmpty()) {
                    params.put("pool", guid);
                }
            }

            params.put("ipaddress", host.getPrivateIpAddress());
            params.put("secondary.storage.vm", "false");

            try {
                resource.configure(host.getName(), params);
            } catch (final ConfigurationException e) {
                logger.warn("Unable to configure resource due to {}", e.getMessage());
                return null;
            }

            if (!resource.start()) {
                logger.warn("Unable to start the resource");
                return null;
            }
        }
        return resource;
    }

    @Override
    public void rescan() {
    }

    protected boolean loadDirectlyConnectedHost(final HostVO host, final boolean forRebalance) {
        return loadDirectlyConnectedHost(host, forRebalance, false);
    }

    protected boolean loadDirectlyConnectedHost(final HostVO host, final boolean forRebalance, final boolean isTransferredConnection) {
        boolean initialized = false;
        ServerResource resource;
        try {
            // load the respective discoverer
            final Discoverer discoverer = _resourceMgr.getMatchingDiscover(host.getHypervisorType());
            if (discoverer == null) {
                logger.info("Could not to find a Discoverer to load the resource: {} for hypervisor type: {}", host, host.getHypervisorType());
                resource = loadResourcesWithoutHypervisor(host);
            } else {
                resource = discoverer.reloadResource(host);
            }

            if (resource == null) {
                logger.warn("Unable to load the resource: {}", host);
                return false;
            }

            initialized = true;
        } finally {
            if (!initialized) {
                if (host != null) {
                    agentStatusTransitTo(host, Event.AgentDisconnected, _nodeId);
                }
            }
        }

        if (forRebalance) {
            tapLoadingAgents(host.getId(), TapAgentsAction.Add);
            final Host h = _resourceMgr.createHostAndAgent(host.getId(), resource, host.getDetails(), false, null, true, isTransferredConnection);
            tapLoadingAgents(host.getId(), TapAgentsAction.Del);

            return h != null;
        } else {
            _executor.execute(new SimulateStartTask(host.getId(), host.getUuid(), host.getName(), resource, host.getDetails()));
            return true;
        }
    }

    protected AgentAttache createAttacheForDirectConnect(final Host host, final ServerResource resource) {
        logger.debug("create DirectAgentAttache for {}", host);
        final DirectAgentAttache attache = new DirectAgentAttache(this, host.getId(), host.getUuid(), host.getName(), host.getHypervisorType(), resource, host.isInMaintenanceStates());

        AgentAttache old;
        synchronized (_agents) {
            old = _agents.put(host.getId(), attache);
        }
        if (old != null) {
            old.disconnect(Status.Removed);
        }

        return attache;
    }

    @Override
    public boolean stop() {

        if (_connection != null) {
            _connection.stop();
        }

        logger.info("Disconnecting agents: {}", _agents.size());
        synchronized (_agents) {
            for (final AgentAttache agent : _agents.values()) {
                final HostVO host = _hostDao.findById(agent.getId());
                if (host == null) {
                    logger.debug("Cannot find host {}", agent);
                } else {
                    if (!agent.forForward()) {
                        agentStatusTransitTo(host, Event.ManagementServerDown, _nodeId);
                    }
                }
            }
        }

        _connectExecutor.shutdownNow();
        _monitorExecutor.shutdownNow();
        _cancelledJobsCheckExecutor.shutdownNow();
        newAgentConnectionsMonitor.shutdownNow();
        return true;
    }

    protected Status getNextStatusOnDisconnection(Host host, final Status.Event event) {
        final Status currentStatus = host.getStatus();
        Status nextStatus;
        if (currentStatus == Status.Down || currentStatus == Status.Alert || currentStatus == Status.Removed) {
            logger.debug("Host {} is already {}", host, currentStatus);
            nextStatus = currentStatus;
        } else {
            try {
                nextStatus = currentStatus.getNextStatus(event);
            } catch (final NoTransitionException e) {
                final String err = String.format("Cannot find next status for %s as current status is %s for agent %s", event, currentStatus, host);
                logger.debug(err);
                throw new CloudRuntimeException(err);
            }
            logger.debug("The next status of agent {} is {}, current status is {}", host, nextStatus, currentStatus);
        }
        return nextStatus;
    }

    /**
     * Deregister {@link AgentAttache} from the {@link AgentManagerImpl}.<br>
     * Unlink {@link AgentManagerImpl#handleDisconnectWithoutInvestigation(AgentAttache, Event, boolean, boolean)},
     * this method does not perform full Host disconnect process with calling
     *
     * @param attache {@link AgentAttache}
     * @param event   {@link Event}
     * @return true if {@link AgentAttache} was deregistered.
     */
    protected boolean handleDeregisterAttache(AgentAttache attache, Event event) {
        logger.info("Attache {} is deregistering with event {}", attache, event);
        boolean isForForward = Optional.ofNullable(attache).filter(AgentAttache::forForward).isPresent();
        if (isForForward) {
            long hostId = attache.getId();
            Status nextStatus = Optional.ofNullable(_hostDao.findById(hostId))
                    .map(host -> getNextStatusOnDisconnection(host, event))
                    .orElseGet(() -> {
                        Status status = Status.Removed;
                        logger.warn(String.format("Can't find host with id %d (%s), use status %s", hostId, attache,
                                status));
                        return status;
                    });

            /* Remove from ping map first before processing other monitors. This is to ensure we do not submit
            same disconnects multiple times in scenarios when system is overloaded and when a particular
            monitor's process disconnect takes too much time.
            */
            _pingMap.remove(hostId);
            logger.debug("Removed agent attache from ping map to prevent multiple disconnects: {}", attache);

            logger.debug("Deregistering attache for {} with state {}", attache, nextStatus);
            Optional.ofNullable(removeAgent(hostId, attache))
                    .ifPresent(removedAttache -> removedAttache.disconnect(nextStatus));
            return true;
        } else {
            logger.warn("Attache {} is not for forward, skip", attache);
        }
        return false;
    }

    protected boolean handleDisconnectWithoutInvestigation(final AgentAttache attache, final Status.Event event, final boolean transitState, final boolean removeAgent) {
        final long hostId = attache.getId();
        boolean result = false;
        GlobalLock joinLock = getHostJoinLock(hostId);
        try {
            logger.debug("Handling disconnect without investigation for {}", attache);
            if (joinLock.lock(getTimeoutSec())) {
                result = disconnectAgent(attache, event, transitState, hostId, joinLock);
            } else {
                logger.warn("Failed to acquire join lock for {} within timeout, " +
                        "disconnect event {} may be lost; another MS node may be processing it", attache, event);
            }
        } finally {
            joinLock.releaseRef();
            logger.debug("Finished handling disconnect without investigation for {}", attache);
        }

        return result;
    }

    private boolean disconnectAgent(AgentAttache attache, Event event, boolean transitState, long hostId, GlobalLock joinLock) {
        try {
            logger.info("Host {} is disconnecting with event {}", attache, event);
            Status nextStatus;
            Status currentStatus;
            final HostVO host = _hostDao.findById(hostId);
            if (host == null) {
                logger.warn("Can't find host with id: {} ({})", hostId, attache);
                currentStatus = null;
                nextStatus = Status.Removed;
            } else {
                currentStatus = host.getStatus();
                nextStatus = getNextStatusOnDisconnection(host, event);
                caService.purgeHostCertificate(host);
            }

            // If Host has "alive" status, let's change it to Alert to let user know host is not Up
            // but there is a change in the state, because in case of slow disconnect processing it may take
            // a time to reflect the status.
            // Ideally would like to see "Disconnecting" state of the Host for such case.
            if (host != null && transitState && currentStatus != null && HOST_STATUSES_CONNECTED.contains(currentStatus)) {
                logger.debug("Changing status of the host {} from {} to {} on event {}", host, currentStatus, nextStatus, event);
                _hostDao.updateState(host.getState(), event, Status.Alert, host, host.getId());
            }
            if (logger.isDebugEnabled()) {
                logger.debug("Deregistering link for {} with state {}", attache, nextStatus);
            }
            removeAgent(attache, nextStatus);

            if (host != null && transitState) {
                // update the state for host in DB as per the event
                disconnectAgent(host, event, _nodeId);
            }
        } finally {
            joinLock.unlock();
        }
        return true;
    }

    private void disconnectHostAgent(final AgentAttache attache, final Status.Event event, final HostVO host, final boolean transitState, final GlobalLock joinLock) {
        try {
            logger.info("Host {} is disconnecting with event {}", attache, event);
            final long hostId = attache.getId();
            Status nextStatus;
            if (host == null) {
                logger.warn("Can't find host with {} ({})", hostId, attache);
                nextStatus = Status.Removed;
            } else {
                nextStatus = getNextStatusOnDisconnection(host, event);
                caService.purgeHostCertificate(host);
            }
            logger.debug("Deregistering link for {} with state {}", attache, nextStatus);

            removeAgent(attache, nextStatus);

            if (host != null && transitState) {
                // update the state for host in DB as per the event
                disconnectAgent(host, event, _nodeId);
            }
        } finally {
            joinLock.unlock();
        }
    }

    protected boolean handleDisconnectWithInvestigation(final AgentAttache attache, Status.Event event) {
        final long hostId = attache.getId();
        HostVO host = _hostDao.findById(hostId);

        if (host != null) {
            Status nextStatus = null;
            try {
                nextStatus = host.getStatus().getNextStatus(event);
            } catch (final NoTransitionException ne) {
                /*
                 * Agent may be currently in status of Down, Alert, Removed, namely there is no next status for some events. Why this can happen? Ask God not me. I hate there was
                 * no piece of comment for code handling race condition. God knew what race condition the code dealt with!
                 */
                logger.debug("Caught exception while getting agent's next status", ne);
            }

            if (nextStatus == Status.Alert) {
                /* OK, we are going to the bad status, let's see what happened */
                logger.info("Investigating why host {} has disconnected with event", host, event);

                Status determinedState = investigate(attache);
                // if state cannot be determined do nothing and bail out
                if (determinedState == null) {
                    if ((System.currentTimeMillis() >> 10) - host.getLastPinged() > AlertWait.value()) {
                        logger.warn("Agent {} state cannot be determined for more than {} ({}) seconds, will go to Alert state",
                                host, AlertWait, AlertWait.value());
                        determinedState = Status.Alert;
                    } else {
                        logger.warn("Agent {} state cannot be determined, do nothing", host);
                        return false;
                    }
                }

                final Status currentStatus = host.getStatus();
                logger.info("The agent from host {} state determined is {}", host, determinedState);

                if (determinedState == Status.Down) {
                    final String message = String.format("Host %s is down. Starting HA on the VMs", host);
                    logger.error(message);
                    if (Status.Down.equals(host.getStatus())) {
                        logger.debug(String.format("Skipping sending alert for %s as it already in %s state",
                                host, host.getStatus()));
                    } else if (!HOST_DOWN_ALERT_UNSUPPORTED_HOST_TYPES.contains(host.getType())) {
                        _alertMgr.sendAlert(AlertManager.AlertType.ALERT_TYPE_HOST, host.getDataCenterId(), host.getPodId(), "Host down, " + host.getId(), message);
                    }
                    event = Status.Event.HostDown;
                } else if (determinedState == Status.Up) {
                    /* Got ping response from host, bring it back */
                    logger.info("Agent is determined to be up and running");
                    agentStatusTransitTo(host, Status.Event.Ping, _nodeId);
                    return false;
                } else if (determinedState == Status.Disconnected) {
                    logger.warn("Agent is disconnected but the host is still up: {} state: {}", host, host.getResourceState());
                    if (currentStatus == Status.Disconnected ||
                            (currentStatus == Status.Up && host.getResourceState() == ResourceState.PrepareForMaintenance)) {
                        if ((System.currentTimeMillis() >> 10) - host.getLastPinged() > AlertWait.value()) {
                            logger.warn("Host {} has been disconnected past the wait time it should be disconnected.", host);
                            event = Status.Event.WaitedTooLong;
                        } else {
                            logger.debug("Host {} has been determined to be disconnected but it hasn't passed the wait time yet.", host);
                            return false;
                        }
                    } else if (currentStatus == Status.Up) {
                        final DataCenterVO dcVO = _dcDao.findById(host.getDataCenterId());
                        final HostPodVO podVO = _podDao.findById(host.getPodId());
                        final String hostDesc = "name: " + host.getName() + " (id:" + host.getUuid() + "), availability zone: " + dcVO.getName() + ", pod: " + podVO.getName();
                        if (host.getType() != Host.Type.SecondaryStorage && host.getType() != Host.Type.ConsoleProxy) {
                            _alertMgr.sendAlert(AlertManager.AlertType.ALERT_TYPE_HOST, host.getDataCenterId(), host.getPodId(), "Host disconnected, " + hostDesc,
                                    "If the agent for host [" + hostDesc + "] is not restarted within " + AlertWait + " seconds, host will go to Alert state");
                        }
                        event = Status.Event.AgentDisconnected;
                    }
                } else {
                    // if we end up here we are in alert state, send an alert
                    final DataCenterVO dcVO = _dcDao.findById(host.getDataCenterId());
                    final HostPodVO podVO = _podDao.findById(host.getPodId());
                    final String podName = podVO != null ? podVO.getName() : "NO POD";
                    final String hostDesc = String.format("%s, availability zone: %s, pod: %s", host, dcVO, podName);
                    _alertMgr.sendAlert(AlertManager.AlertType.ALERT_TYPE_HOST,
                            host.getDataCenterId(), host.getPodId(),
                            String.format("Host in ALERT state, %s", hostDesc),
                            String.format("In availability zone %s, host is in alert state: %s", dcVO, host));
                }
            } else {
                logger.debug("The next status of agent {} is not Alert, no need to investigate what happened", host);
            }
        }
        handleDisconnectWithoutInvestigation(attache, event, true, true);
        host = _hostDao.findById(hostId); // Maybe the host magically reappeared?
        if (host != null && host.getStatus() == Status.Down) {
            _haMgr.scheduleRestartForVmsOnHost(host, true, HighAvailabilityManager.ReasonType.HostDown);
            reconcileCommandService.updateReconcileCommandToInterruptedByHostId(hostId);
        }
        return true;
    }

    protected class DisconnectTask extends ManagedContextRunnable {
        AgentAttache _attache;
        Status.Event _event;
        boolean _investigate;

        DisconnectTask(final AgentAttache attache, final Status.Event event, final boolean investigate) {
            _attache = attache;
            _event = event;
            _investigate = investigate;
        }

        @Override
        protected void runInContext() {
            try {
                if (_investigate) {
                    handleDisconnectWithInvestigation(_attache, _event);
                } else {
                    handleDisconnectWithoutInvestigation(_attache, _event, true, false);
                }
            } catch (final Exception e) {
                logger.error("Exception caught while handling disconnect: ", e);
            }
        }
    }

    @Override
    public Answer easySend(final Long hostId, final Command cmd) {
        try {
            final Host h = _hostDao.findById(hostId);
            if (h == null || h.getRemoved() != null) {
                logger.debug("Host with id {} doesn't exist", hostId);
                return null;
            }
            final Status status = h.getStatus();
            if (!status.equals(Status.Up) && !status.equals(Status.Connecting)) {
                logger.debug("Can not send command {} due to Host {} not being up", cmd, h);
                return null;
            }
            final Answer answer = send(hostId, cmd);
            if (answer == null) {
                logger.warn("send returns null answer");
                return null;
            }

            if (logger.isDebugEnabled() && answer.getDetails() != null) {
                logger.debug("Details from executing {}: {}", cmd.getClass(), answer.getDetails());
            }

            return answer;
        } catch (final AgentUnavailableException e) {
            logger.warn("Failed to send command {} to Host {}: {}", cmd.getClass().getSimpleName(), hostId, e.getLocalizedMessage(), e);
            return null;
        } catch (final OperationTimedoutException e) {
            logger.warn("Timed out to send command {} to Host {}: {}", cmd.getClass().getSimpleName(), hostId, e.getLocalizedMessage(), e);
            return null;
        } catch (final OperationCancelledException e) {
            logger.info(e.getMessage());
            throw e;
        } catch (final Exception e) {
            logger.warn("Exception while sending command {} to Host {}: {}", cmd.getClass().getSimpleName(), hostId, e.getLocalizedMessage(), e);
            return null;
        }
    }

    @Override
    public Answer[] send(final Long hostId, final Commands cmds) throws AgentUnavailableException, OperationTimedoutException {
        int wait = 0;
        if (cmds.size() > 1) {
            logger.debug("Checking the wait time in seconds to be used for the following commands : {}. If there are multiple commands sent at once," +
                    "then max wait time of those will be used", cmds);
        }

        for (final Command cmd : cmds) {
            if (cmd.getWait() > wait) {
                wait = cmd.getWait();
            }
        }
        return send(hostId, cmds, wait);
    }

    @Override
    public void reconnect(final long hostId) throws AgentUnavailableException {
        HostVO host = _hostDao.findById(hostId);
        if (host == null) {
            throw new CloudRuntimeException("Unable to find host: " + hostId);
        }

        if (host.getRemoved() != null) {
            throw new CloudRuntimeException(String.format(
                    "Host has already been removed: %s", host));
        }

        if (host.getStatus() == Status.Disconnected) {
            logger.debug("Host is already disconnected, no work to be done: {}", host);
            return;
        }

        if (host.getStatus() != Status.Up && host.getStatus() != Status.Alert && host.getStatus() != Status.Rebalancing) {
            throw new CloudRuntimeException(String.format(
                    "Unable to disconnect host because it is not in the correct state: host=%s; Status=%s",
                    host, host.getStatus()));
        }

        AgentAttache attache = findAttache(hostId);
        if (attache == null) {
            throw new CloudRuntimeException(String.format(
                    "Unable to disconnect host because it is not connected to this server: %s",
                    host));
        }
        disconnectWithoutInvestigation(attache, Event.ShutdownRequested);
    }

    @Override
    public void notifyMonitorsOfHostAboutToBeRemoved(long hostId) {
        for (final Pair<Integer, Listener> monitor : _hostMonitors) {
            logger.debug("Sending host about to be removed to listener: {}", monitor.second().getClass().getSimpleName());

            monitor.second().processHostAboutToBeRemoved(hostId);
        }
    }

    @Override
    public void notifyMonitorsOfRemovedHost(long hostId, long clusterId) {
        for (final Pair<Integer, Listener> monitor : _hostMonitors) {
            logger.debug("Sending host removed to listener: {}", monitor.second().getClass().getSimpleName());

            monitor.second().processHostRemoved(hostId, clusterId);
        }
    }

    /**
     * Executes only {@link Event#AgentDisconnected} and {@link Event#ShutdownRequested} requests.
     *
     * @param hostId Host Id
     * @param event  {@link Event}
     * @return {@link Boolean#TRUE} if request is successful or have been anything done (mostly useless as it does
     * not reflect resource state change)
     * @throws AgentUnavailableException
     */
    public boolean executeUserRequest(final long hostId, final Event event) throws AgentUnavailableException {
        if (event == Event.AgentDisconnected) {
            AgentAttache attache;
            attache = findAttache(hostId);
            logger.debug("Received agent disconnect event for host {} ({})", hostId, attache);
            if (attache != null) {
                handleDisconnectWithoutInvestigation(attache, Event.AgentDisconnected, true, true);
            }
            return true;
        }
        if (event == Event.ShutdownRequested) {
            try {
                reconnect(hostId);
            } catch (CloudRuntimeException e) {
                logger.debug("Error on shutdown request for hostID: {} ({})", hostId, findAttache(hostId), e);
                return false;
            }
            return true;
        }
        return false;
    }

    @Override
    public boolean isAgentAttached(final long hostId) {
        final AgentAttache agentAttache = findAttache(hostId);
        return agentAttache != null;
    }

    protected AgentAttache createAttacheForConnect(final HostVO host, final Link link) {
        logger.debug("create ConnectedAgentAttache for {}", host);
        final AgentAttache attache = new ConnectedAgentAttache(this, host.getId(), host.getUuid(), host.getName(), host.getHypervisorType(), link, host.isInMaintenanceStates());
        link.attach(attache);

        AgentAttache old;
        synchronized (_agents) {
            old = _agents.put(host.getId(), attache);
        }
        if (old != null) {
            old.disconnect(Status.Removed);
        }

        return attache;
    }

    private AgentAttache sendReadyAndGetAttache(HostVO host, ReadyCommand ready, Link link, StartupCommand[] startup) throws ConnectionException {
        AgentAttache attache;
        GlobalLock joinLock = getHostJoinLock(host.getId());
        try {
            long processStart = System.currentTimeMillis();
            int timeOutSec = getTimeoutSec();
            if (joinLock.lock(timeOutSec)) {
                logProcessingStart(host, joinLock);
                try {
                    updateReadyCommandWithMSList(host, ready, startup);
                    attache = createAndNotifyAttache(host, link, startup);
                } finally {
                    logProcessingFinish(host, joinLock, processStart);
                    joinLock.unlock();
                }
            } else {
                throw createLockAcquisitionException(host, joinLock, timeOutSec, processStart);
            }
        } finally {
            joinLock.releaseRef();
        }

        return attache;
    }

    private void logProcessingStart(HostVO host, GlobalLock joinLock) {
        StringBuilder msgBuilder = getSummaryMsgBuilder("Processing Host connection started",
                EventTypes.EVENT_HOST_RECONNECT, host.getUuid(), host.getName(), joinLock.getName(), null, null, null);
        logger.info(msgBuilder.toString());
    }

    private void logProcessingFinish(HostVO host, GlobalLock joinLock, long processStart) {
        long processFinish = System.currentTimeMillis() - processStart;
        StringBuilder msgBuilder = getSummaryMsgBuilder("Processing Host connection finished",
                EventTypes.EVENT_HOST_RECONNECT, host.getUuid(), host.getName(), joinLock.getName(), null, null,
                processFinish);
        logger.info(msgBuilder.toString());
    }

    private void updateReadyCommandWithMSList(HostVO host, ReadyCommand ready, StartupCommand[] startup) {
        List<String> agentMSHostList = new ArrayList<>();
        String lbAlgorithm = null;

        if (startup != null && startup.length > 0) {
            String agentMSHosts = startup[0].getMsHostList();
            if (StringUtils.isNotEmpty(agentMSHosts)) {
                String[] msHosts = agentMSHosts.split("@");
                if (msHosts.length > 1) {
                    lbAlgorithm = msHosts[1];
                }
                agentMSHostList.addAll(Arrays.asList(msHosts[0].split(",")));
            }
        }

        if (!indirectAgentLB.compareManagementServerListAndLBAlgorithm(host.getId(), host.getDataCenterId(), agentMSHostList, lbAlgorithm)) {
            setReadyCommandMSList(host, ready);
        }
    }

    public List<String> getAvoidMsList() {
        List<String> nonUpMsIps = _mshostDao.listNonUpStateMsIPs();
        if (!ManagementServerAddressUtil.isManagementServerAddressListUsingHostnames()) {
            return nonUpMsIps;
        }
        // agents hold the configured addresses, which may be aliases of the persisted hostnames
        return ManagementServerAddressUtil.getConfiguredAddresses(_mshostDao.listNonUpStateMsHostnames(), nonUpMsIps);
    }

    private void setReadyCommandMSList(HostVO host, ReadyCommand ready) {
        List<String> newMSList = indirectAgentLB.getManagementServerList(host.getId(), host.getDataCenterId(), null);
        ready.setMsHostList(newMSList);
        List<String> avoidMsList = getAvoidMsList();
        ready.setAvoidMsHostList(avoidMsList);
        ready.setLbAlgorithm(indirectAgentLB.getLBAlgorithmName());
        ready.setLbCheckInterval(indirectAgentLB.getLBPreferredHostCheckInterval(host.getClusterId()));
        logger.debug("Agent's management server host list is not up to date, sending list update:{}", newMSList);
    }

    private AgentAttache createAndNotifyAttache(HostVO host, Link link, StartupCommand[] startup) throws ConnectionException {
        AgentAttache attache = createAttacheForConnect(host, link);
        return notifyMonitorsOfConnection(attache, startup, false);
    }

    private ConnectionException createLockAcquisitionException(HostVO host, GlobalLock joinLock, int timeOutSec, long processStart) {
        long processFinish = System.currentTimeMillis() - processStart;
        String title = "Failed to connect Host";
        String summary = String.format("Failure due to unable to acquire lock %s during %d seconds",
                joinLock.getName(), timeOutSec);

        StringBuilder msgBuilder = getSummaryMsgBuilder(title, EventTypes.EVENT_HOST_RECONNECT, host.getUuid(),
                host.getName(), joinLock.getName(), summary, null, processFinish);

        ConnectionException ex = new ConnectionException(true, String.format("Unable to acquire lock on host %s",
                host));
        logger.fatal(msgBuilder.toString(), ex);

        return ex;
    }

    private StringBuilder getSummaryMsgBuilder(String title, String eventType, String hostUuid, String hostName, String lockName, String details, String monitorClassName, Long durationMs) {
        StringBuilder msgBuilder = new StringBuilder();
        msgBuilder.append("\n================================================================================\n\n");
        msgBuilder.append(title).append(":\n\n");
        msgBuilder.append(String.format("event_name=%s\n", eventType));
        msgBuilder.append(String.format("host_name=%s\n", hostName));
        msgBuilder.append(String.format("host_uuid=%s\n", hostUuid));
        if (org.apache.commons.lang3.StringUtils.isNotEmpty(lockName)) {
            msgBuilder.append(String.format("lock_name=%s\n", lockName));
        }
        msgBuilder.append(String.format("ms_id=%s\n", _nodeId));
        if (org.apache.commons.lang3.StringUtils.isNotEmpty(details)) {
            msgBuilder.append(details).append("\n");
        }
        if (org.apache.commons.lang3.StringUtils.isNotEmpty(monitorClassName)) {
            msgBuilder.append(String.format("monitor_class=%s\n", monitorClassName));
        }
        if (durationMs != null) {
            msgBuilder.append(String.format("process_duration=%s\n", DateUtil.formatMillis(durationMs)));
            msgBuilder.append(String.format("process_duration_ms=%s\n", durationMs));
        }
        msgBuilder.append("\n\n================================================================================\n");
        return msgBuilder;
    }

    /**
     * Generates timeout for {@link GlobalLock#lock(int)} in seconds
     * using {@link AgentManagerImpl#BASE_TIMEOUT_SEC} and {@link AgentManagerImpl#JITTER_TIMEOUT_SEC}.
     */
    private int getTimeoutSec() {
        return BASE_TIMEOUT_SEC + _random.nextInt(2 * JITTER_TIMEOUT_SEC + 1) - JITTER_TIMEOUT_SEC;
    }

    private AgentAttache handleConnectedAgent(Link link, StartupCommand[] startup, Request request) {
        AgentAttache attache = null;
        ReadyCommand ready = null;
        try {
            final HostVO host = _resourceMgr.createHostVOForConnectedAgent(startup);
            if (host != null) {
                checkHostArchOnCluster(host);
                ready = new ReadyCommand(host, NumbersUtil.enableHumanReadableSizes);
                attache = sendReadyAndGetAttache(host, ready, link, startup);
            }
        } catch (final Exception e) {
            // FIXME: Agent is already disconnected, there is no place where to send the command
            logger.debug("Failed to handle host connection: ", e);
            ready = new ReadyCommand(null);
            ready.setDetails(e.toString());
        } finally {
            if (ready == null) {
                ready = new ReadyCommand(null);
            }
        }

        try {
            if (attache == null) {
                if (!link.isTerminated()) {
                    // FIXME: it does not make any sense here as link already closed
                    final Request readyRequest = new Request(-1, _nodeId, ready, false);
                    readyRequest.logD("Sending ");
                    link.send(readyRequest.getBytes());
                } else {
                    logger.warn("Not sending any request to the agent as link is terminated");
                }
            } else {
                easySend(attache.getId(), ready);
            }
        } catch (final Exception e) {
            logger.debug("Failed to send ready command:", e);
        }
        return attache;
    }

    private void checkHostArchOnCluster(HostVO host) {
        Cluster cluster = _resourceMgr.getCluster(host.getClusterId());
        if (cluster != null && !cluster.getArch().equals(host.getArch())) {
            String msg = String.format("The host %s has arch %s and cannot be added to the %s cluster %s",
                    host.getName(), host.getArch().getType(), cluster.getArch().getType(), cluster.getName());
            logger.error(msg);
            throw new CloudRuntimeException(msg);
        }
    }

    protected class SimulateStartTask extends ManagedContextRunnable {
        ServerResource resource;
        Map<String, String> details;
        long id;
        String uuid;
        String name;

        public SimulateStartTask(final long id, String uuid, String name, final ServerResource resource, final Map<String, String> details) {
            this.id = id;
            this.resource = resource;
            this.details = details;
            this.uuid = uuid;
            this.name = name;
        }

        @Override
        protected void runInContext() {
            try {
                logger.debug("Simulating start for resource {} (id: {}, uuid: {}, name {})", resource.getName(), id, uuid, name);

                if (tapLoadingAgents(id, TapAgentsAction.Add)) {
                    try {
                        final AgentAttache agentattache = findAttache(id);
                        if (agentattache == null) {
                            logger.debug("Creating agent for host [id: {}, uuid: {}, name: {}]", id, uuid, name);
                            _resourceMgr.createHostAndAgent(id, resource, details, false, null, false);
                            logger.debug("Completed creating agent for host [id: {}, uuid: {}, name: {}", id, uuid, name);
                        } else {
                            logger.debug("Agent already created in another thread for host [id: {}, uuid: {}, name: {}], ignore this", id, uuid, name);
                        }
                    } finally {
                        tapLoadingAgents(id, TapAgentsAction.Del);
                    }
                } else {
                    logger.debug("Agent creation already getting processed in another thread for host [id: {}, uuid: {}, name: {}], ignore this", id, uuid, name);
                }
            } catch (final Exception e) {
                logger.warn("Unable to simulate start on resource [id: {}, uuid: {}, name: {}] name {}", id, uuid, name, resource.getName(), e);
            }
        }
    }

    /**
     * Handles Agent {@link Status#Connecting} process after receiving {@link StartupRoutingCommand} from the Agent.
     */
    protected class HandleAgentConnectTask extends ManagedContextRunnable {
        Link _link;
        Command[] _cmds;
        Request _request;

        HandleAgentConnectTask(final Link link, final Command[] cmds, final Request request) {
            _link = link;
            _cmds = cmds;
            _request = request;
        }

        @Override
        protected void runInContext() {
            _request.logD("Processing the first command");
            final StartupCommand[] startups = new StartupCommand[_cmds.length];
            for (int i = 0; i < _cmds.length; i++) {
                startups[i] = (StartupCommand)_cmds[i];
            }

            if (_link.isTerminated()) {
                logger.warn("Link is already terminated for agent: {}, skipping connection processing", _request);
                if (startups[0] != null && startups[0].getGuid() != null) {
                    _processingAgentGuids.remove(startups[0].getGuid());
                }
                unregisterNewConnection(_link.getSocketAddress());
                return;
            }

            try {
                AgentAttache attache = handleConnectedAgent(_link, startups, _request);
                if (attache == null) {
                    logger.warn("Unable to create attache for agent: {}", _request);
                }
            } finally {
                if (startups[0] != null && startups[0].getGuid() != null) {
                    _processingAgentGuids.remove(startups[0].getGuid());
                }
                unregisterNewConnection(_link.getSocketAddress());
            }
        }
    }

    protected void connectAgent(final Link link, final Command[] cmds, final Request request) {
        // send startup answer to agent in the very beginning, so agent can move on without waiting for the answer for an undetermined time,
        // if we put this logic into another thread pool.
        // Build the startup answer — populated for all cases (success and reject)
        StartupAnswer[] answers = new StartupAnswer[cmds.length];
        for (int i = 0; i < cmds.length; i++) {
            Command cmd = cmds[i];
            if (cmd instanceof StartupRoutingCommand || cmd instanceof StartupProxyCommand
                    || cmd instanceof StartupSecondaryStorageCommand || cmd instanceof StartupStorageCommand) {
                StartupAnswer answer = new StartupAnswer((StartupCommand) cmds[i], 0, "", "", mgmtServiceConf.getPingInterval());
                answer.setParams(ConfigKeyUtil.toMap(BackoffConfiguration.value()));
                answer.setAgentHostStatusCheckDelaySec(AgentHostStatusCheckDelay.value());
                answers[i] = answer;
            }
        }

        if (answers[0] == null) {
            // The leading command has no startup answer (an unhandled StartupCommand subtype, or a
            // non-startup command as cmds[0]). Avoid the NullPointerException in the send/getResult
            // path below and release the connection slot before returning.
            logger.warn("No startup answer built for leading command {}; skipping connect processing", cmds[0] != null ? cmds[0].getClass().getSimpleName() : "null");
            unregisterNewConnection(link.getSocketAddress());
            return;
        }

        // Dedup: if this agent GUID is already being processed, reject and redirect back to this MS
        String agentGuid = null;
        for (Command cmd : cmds) {
            if (cmd instanceof StartupCommand) {
                agentGuid = ((StartupCommand) cmd).getGuid();
                break;
            }
        }
        if (agentGuid != null && _processingAgentGuids.putIfAbsent(agentGuid, Boolean.TRUE) != null) {
            logger.info("Duplicate connection from agent GUID {}, rejecting and redirecting to same MS", agentGuid);
            answers[0].setResult(false);
            answers[0].setDetails("Duplicate connection, retry this MS");
            answers[0].setRetryCurrentMs(true);
        }

        try {
            link.send(new Response(request, answers[0], _nodeId, -1).toBytes());
        } catch (ClosedChannelException e) {
            logger.debug("Failed to send startup answer: {}", e.getMessage(), e);
        }

        if (answers[0].getResult()) {
            try {
                _connectExecutor.execute(new HandleAgentConnectTask(link, cmds, request));
            } catch (RejectedExecutionException e) {
                // The task that would release the dedup GUID and the new-connection slot will not run,
                // so clean them up here to avoid leaking the connection and permanently stranding the GUID.
                logger.warn("Failed to schedule agent connect task for GUID {}; releasing dedup state", agentGuid, e);
                if (agentGuid != null) {
                    _processingAgentGuids.remove(agentGuid);
                }
                unregisterNewConnection(link.getSocketAddress());
            }
        } else {
            // Duplicate/rejected connection: HandleAgentConnectTask (which unregisters the connection) is
            // not scheduled, so release the new-connection slot here. The GUID is owned by the in-flight
            // task that claimed it first, so it is intentionally not removed here.
            unregisterNewConnection(link.getSocketAddress());
        }
    }

    public class AgentHandler extends Task {
        public AgentHandler(final Task.Type type, final Link link, final byte[] data) {
            super(type, link, data);
        }

        private void processHostHealthCheckResult(Boolean hostHealthCheckResult, long hostId) {
            if (hostHealthCheckResult == null) {
                return;
            }
            HostVO host = _hostDao.findById(hostId);
            if (host == null) {
                logger.error("Unable to find host with ID: {}", hostId);
                return;
            }
            if (!BooleanUtils.toBoolean(EnableKVMAutoEnableDisable.valueIn(host.getClusterId()))) {
                logger.debug("{} is disabled for the cluster {}, cannot process the health check result " +
                        "received for {}", EnableKVMAutoEnableDisable.key(), host.getClusterId(), host);
                return;
            }

            ResourceState.Event resourceEvent = hostHealthCheckResult ? ResourceState.Event.Enable : ResourceState.Event.Disable;

            try {
                logger.info("Host health check {}, auto {} KVM host: {}",
                        hostHealthCheckResult ? "succeeds" : "fails",
                        hostHealthCheckResult ? "enabling" : "disabling",
                        host);
                _resourceMgr.autoUpdateHostAllocationState(hostId, resourceEvent);
            } catch (NoTransitionException e) {
                logger.error("Cannot Auto {} host: {}", resourceEvent, host, e);
            }
        }

        private void processStartupRoutingCommand(StartupRoutingCommand startup, long hostId) {
            if (startup == null) {
                logger.error("Empty StartupRoutingCommand received");
                return;
            }
            Boolean hostHealthCheckResult = startup.getHostHealthCheckResult();
            processHostHealthCheckResult(hostHealthCheckResult, hostId);
        }

        /**
         * Process out of band {@link PingCommand} and return back "avoid MS list"
         * and request to reconnect (instead of throwing away).
         */
        private void processPingCommand(Link link, PingCommand cmd, Request request) {
            ThreadContextCommandUtil.propagateContextFromCommand(cmd);
            boolean sendStartup = cmd instanceof PingRoutingCommand && ((PingRoutingCommand) cmd).isGatewayAccessible();
            PingAnswer answer = new PingAnswer(cmd, getAvoidMsList(), sendStartup);
            Response response = new Response(request, new Answer[]{answer}, _nodeId, cmd.getHostId());
            response.setSequence(request.getSequence());
            response.logD("Sending:", true);
            try {
                link.send(response.toBytes());
            } catch (final ClosedChannelException e) {
                logger.warn("Unable to send response because connection is closed: " + response, e);
            }
        }

        private void processPingRoutingCommand(PingRoutingCommand pingRoutingCommand, long hostId) {
            if (pingRoutingCommand == null) {
                logger.error("Empty PingRoutingCommand received");
                return;
            }
            Boolean hostHealthCheckResult = pingRoutingCommand.getHostHealthCheckResult();
            processHostHealthCheckResult(hostHealthCheckResult, hostId);
        }

        protected void processRequest(final Link link, final Request request) {
            final AgentAttache attache = (AgentAttache)link.attachment();
            final Command[] cmds = request.getCommands();
            Command cmd = cmds[0];
            boolean logD = true;

            ThreadContextCommandUtil.propagateContextFromCommand(cmd);

            if (attache == null) {
                // FIXME: if there are more than one command and first is not startup command,
                //  then startup command will never be processed as expected
                if (cmd instanceof StartupCommand) {
                    // submit the task for execution
                    request.logD("Scheduling the first command ");
                    connectAgent(link, cmds, request);
                } else if (cmd instanceof AgentConnectStatusCommand) {
                    processAgentConnectStatusCommand(link, (AgentConnectStatusCommand) cmd, request);
                } else if (cmd instanceof PingCommand) {
                    processPingCommand(link, (PingCommand) cmd, request);
                    // FIXME: ShutdownCommand observed as "throwing away..." more than 4000 times
//                } else if (cmd instanceof ShutdownCommand) {
                } else {
                    logger.warn("Throwing away a request because it came through as the first command on a connect: {}", request);
                }
                return;
            } else if (cmd instanceof StartupCommand) {
                connectAgent(link, cmds, request);
            }

            final long hostId = attache.getId();

            if (logger.isDebugEnabled()) {
                if (cmd instanceof PingRoutingCommand) {
                    logD = false;
                    logger.debug("Ping from Routing host {}", attache);
                    logger.debug("SeqA {}-{}: Processing {}", hostId, request.getSequence(), request);
                } else if (cmd instanceof PingCommand) {
                    logD = false;
                    logger.debug("Ping from {}", attache);
                    logger.debug("SeqA {}-{}: Processing {}", hostId, request.getSequence(), request);
                } else {
                    logger.debug("SeqA {}-{}: {}", hostId, request.getSequence(), request);
                }
            }

            final Answer[] answers = new Answer[cmds.length];
            for (int i = 0; i < cmds.length; i++) {
                cmd = cmds[i];
                Answer answer;
                try {
                    if (cmd instanceof StartupRoutingCommand) {
                        final StartupRoutingCommand startup = (StartupRoutingCommand) cmd;
                        processStartupRoutingCommand(startup, hostId);
                        answer = new StartupAnswer(startup, attache.getId(), attache.getUuid(), attache.getName(), mgmtServiceConf.getPingInterval());
                    } else if (cmd instanceof StartupProxyCommand) {
                        final StartupProxyCommand startup = (StartupProxyCommand) cmd;
                        answer = new StartupAnswer(startup, attache.getId(), attache.getUuid(), attache.getName(), mgmtServiceConf.getPingInterval());
                    } else if (cmd instanceof StartupSecondaryStorageCommand) {
                        final StartupSecondaryStorageCommand startup = (StartupSecondaryStorageCommand) cmd;
                        answer = new StartupAnswer(startup, attache.getId(), attache.getUuid(), attache.getName(), mgmtServiceConf.getPingInterval());
                    } else if (cmd instanceof StartupStorageCommand) {
                        final StartupStorageCommand startup = (StartupStorageCommand) cmd;
                        answer = new StartupAnswer(startup, attache.getId(), attache.getUuid(), attache.getName(), mgmtServiceConf.getPingInterval());
                    } else if (cmd instanceof ShutdownCommand) {
                        final ShutdownCommand shutdown = (ShutdownCommand)cmd;
                        final String reason = shutdown.getReason();
                        logger.info("Host {} has informed us that it is shutting down with reason {} and detail {}", attache, reason, shutdown.getDetail());
                        if (reason.equals(ShutdownCommand.Update)) {
                            throw new CloudRuntimeException("Agent update not implemented");
                        } else if (reason.equals(ShutdownCommand.Requested)) {
                            disconnectWithoutInvestigation(attache, Event.ShutdownRequested);
                        }
                        return;
                    } else if (cmd instanceof AgentControlCommand) {
                        answer = handleAgentControlCommand(attache, (AgentControlCommand) cmd);
                    } else if (cmd instanceof AgentConnectStatusCommand) {
                        answer = handleAgentConnectStatusCommand(attache, (AgentConnectStatusCommand) cmd);
                    } else {
                        handleCommands(attache, request.getSequence(), new Command[] {cmd});
                        if (cmd instanceof PingCommand) {
                            final long cmdHostId = ((PingCommand)cmd).getHostId();
                            boolean requestStartupCommand = false;

                            final HostVO host = _hostDao.findById(cmdHostId);
                            boolean gatewayAccessible = true;
                            // if the router is sending a ping, verify the
                            // gateway was pingable
                            if (cmd instanceof PingRoutingCommand) {
                                processPingRoutingCommand((PingRoutingCommand) cmd, hostId);
                                gatewayAccessible = ((PingRoutingCommand)cmd).isGatewayAccessible();

                                if (host != null) {
                                    if (!gatewayAccessible) {
                                        // alert that host lost connection to
                                        // gateway (cannot ping the default route)
                                        final DataCenterVO dcVO = _dcDao.findById(host.getDataCenterId());
                                        final HostPodVO podVO = _podDao.findById(host.getPodId());
                                        final String hostDesc = String.format("%s, availability zone: %s, pod: %s", host, dcVO, podVO);

                                        _alertMgr.sendAlert(AlertManager.AlertType.ALERT_TYPE_ROUTING, host.getDataCenterId(), host.getPodId(), "Host lost connection to gateway, " + hostDesc,
                                                "Host [" + hostDesc + "] lost connection to gateway (default route) and is possibly having network connection issues.");
                                    } else {
                                        _alertMgr.clearAlert(AlertManager.AlertType.ALERT_TYPE_ROUTING, host.getDataCenterId(), host.getPodId());
                                    }
                                } else {
                                    logger.debug("Not processing {} for agent id={}; can't find the host in the DB", PingRoutingCommand.class.getSimpleName(), cmdHostId);
                                }
                            }

                            if (host != null && gatewayAccessible) {
                                requestStartupCommand = sendRequestStartupCommand(hostId, host);;
                            }
                            final List<String> avoidMsList = getAvoidMsList();
                            answer = new PingAnswer((PingCommand)cmd, avoidMsList, requestStartupCommand);

                            // Add or update reconcile tasks
                            reconcileCommandService.processCommand(cmd, answer);
                        } else if (cmd instanceof ReadyAnswer) {
                            final HostVO host = _hostDao.findById(attache.getId());
                            if (host == null) {
                                logger.debug("Cant not find host with id: {} ({})", attache.getId(), attache);
                            }
                            answer = new Answer(cmd);
                        } else {
                            answer = new Answer(cmd);
                        }
                    }
                } catch (final Throwable th) {
                    logger.error("Caught: ", th);
                    answer = new Answer(cmd, false, th.getMessage());
                }
                answers[i] = answer;
            }

            final Response response = new Response(request, answers, _nodeId, attache.getId());
            if (logD) {
                logger.debug("SeqA {}-: Sending {}", attache.getId(), response.getSequence(), response);
            } else {
                logger.trace("SeqA {}-: Sending {} {}", response.getSequence(), response, attache.getId());
            }
            try {
                link.send(response.toBytes());
            } catch (final ClosedChannelException e) {
                logger.error("Unable to send response because connection is closed: {}", response, e);
            }
        }

        /**
         * Determines whether a startup command should be requested from the agent based on host status.
         * <p>
         * This method checks if the host's current status is considered "alive" according to the configured
         * alive host statuses. If the host status is not in the alive list and the host join lock is available,
         * it indicates that a startup command should be requested to re-establish proper host connectivity.
         * The lock check prevents conflicts when the host is already in the process of connecting or reconnecting.
         * </p>
         *
         * @param hostId the unique identifier of the host
         * @param host the host entity containing current status information
         * @return true if a startup command should be requested from the agent, false otherwise
         *
         * @see #getAliveHostStatuses()
         * @see GlobalLock#isLockAvailable(String)
         */
        private boolean sendRequestStartupCommand(long hostId, HostVO host) {
            boolean requestStartup = false;
            Set<Status> aliveStatuses = getAliveHostStatuses();
            if (host.getStatus() == null || !aliveStatuses.contains(host.getStatus())) {
                boolean lockAvailable = GlobalLock.isLockAvailable(getHostJoinLockName(hostId));
                if (!lockAvailable) {
                    logger.debug("Ping from host {}: requesting startup command " +
                            "due to host status ({}) is not considered as alive ({}), " +
                            "however the lock is not available, skipping", host, host.getStatus(), aliveStatuses);
                } else {
                    requestStartup = true;
                    logger.debug("Ping from host {}: requesting startup command " +
                            "due to host status ({}) is not considered as alive ({})", host, host.getStatus(), aliveStatuses);
                }
            }
            return requestStartup;
        }

        protected void processResponse(final Link link, final Response response) {
            final AgentAttache attache = (AgentAttache)link.attachment();
            if (attache == null) {
                logger.warn("Unable to process: {}", response);
            } else if (!attache.processAnswers(response.getSequence(), response)) {
                logger.info("Host {} - Seq {}: Response is not processed: {}", attache, response.getSequence(), response);
            }
        }

        private AgentControlAnswer handleAgentControlCommand(final AgentAttache attache, final AgentControlCommand cmd) {
            AgentControlAnswer answer;

            for (final Pair<Integer, Listener> listener : _cmdMonitors) {
                answer = listener.second().processControlCommand(attache.getId(), cmd);
                if (answer != null) {
                    return answer;
                }
            }

            logger.warn("No handling of agent control command: {} sent from {}", cmd, attache);
            return new AgentControlAnswer(cmd);
        }

        private void processAgentConnectStatusCommand(Link link, AgentConnectStatusCommand cmd, Request request) {
            request.logD("Processing:", true);
            Long hostId = cmd.getHostId();
            // first try to find Host by id
            HostVO hostVo = Optional.ofNullable(hostId)
                    .filter(id -> id > 0)
                    .map(_hostDao::findById)
                    // fallback to Host guid
                    .orElseGet(() -> Optional.ofNullable(cmd.getHostGuid())
                            .map(_hostDao::findByGuid)
                            // then finally by name
                            .orElseGet(() -> Optional.ofNullable(cmd.getHostName())
                                    .map(_hostDao::findByName)
                                    .orElse(null)));

            AgentConnectStatusAnswer answer;
            if (hostVo != null) {
                answer = getConnectStatusAnswer(hostVo, cmd);
            } else {
                String details = String.format("Unable to find Host in DB with id %s guid %s name %s", hostId,
                        cmd.getHostGuid(), cmd.getHostName());
                answer = getAgentConnectStatusAnswer(cmd, "N/A", "N/A", true, Status.Unknown, details);
            }

            Response response = new Response(request, new Answer[]{answer}, _nodeId, Optional.ofNullable(hostId).orElse(-1L));
            response.setSequence(request.getSequence());
            response.logD("Sending:", true);
            try {
                link.send(response.toBytes());
            } catch (final ClosedChannelException e) {
                logger.warn("Unable to send response because connection is closed: " + response);
            }
        }

        @Override
        protected void doTask(final Task task) throws TaskExecutionException {
            try (TransactionLegacy txn = TransactionLegacy.open(TransactionLegacy.CLOUD_DB)) {
                final Type type = task.getType();
                if (type == Type.DATA) {
                    final byte[] data = task.getData();
                    try {
                        final Request event = Request.parse(data);
                        if (event instanceof Response) {
                            processResponse(task.getLink(), (Response) event);
                        } else {
                            processRequest(task.getLink(), event);
                        }
                    } catch (final UnsupportedVersionException e) {
                        logger.warn(e.getMessage());
                    } catch (final Exception e) {
                        final String message = String.format("Exception occurred when executing tasks! Error '%s'", e.getMessage());
                        logger.error(message);
                        throw new TaskExecutionException(message, e);
                    }
                } else if (type == Type.CONNECT) {
                    logger.debug("Received connect");
                } else if (type == Type.DISCONNECT) {
                    logger.debug("Received disconnect");
                    final Link link = task.getLink();
                    final AgentAttache attache = (AgentAttache) link.attachment();
                    if (attache != null) {
                        disconnectWithInvestigation(attache, Event.AgentDisconnected);
                    } else {
                        logger.info("Connection from {} closed but no cleanup was done.", link.getIpAddress());
                        link.close();
                        link.terminated();
                    }
                }
            }
        }
    }

    protected AgentManagerImpl() {
    }

    public boolean tapLoadingAgents(final Long hostId, final TapAgentsAction action) {
        synchronized (_loadingAgents) {
            if (action == TapAgentsAction.Add) {
                if (_loadingAgents.contains(hostId)) {
                    return false;
                } else {
                    _loadingAgents.add(hostId);
                }
            } else if (action == TapAgentsAction.Del) {
                _loadingAgents.remove(hostId);
            } else if (action == TapAgentsAction.Contains) {
                return _loadingAgents.contains(hostId);
            } else {
                throw new CloudRuntimeException("Unknown TapAgentsAction " + action);
            }
        }
        return true;
    }

    @Override
    public boolean agentStatusTransitTo(final HostVO host, final Status.Event e, final long msId) {
        logger.debug("[Resource state = {}, Agent event = , Host = {}]",
                host.getResourceState(), e.toString(), host);

        host.setManagementServerId(msId);
        try {
            return _statusStateMachine.transitTo(host, e, host.getId(), _hostDao);
        } catch (final NoTransitionException e1) {
            logger.debug("Cannot transit agent status with event {} for host {}, management server id is {}", e, host, msId);
            throw new CloudRuntimeException(String.format(
                    "Cannot transit agent status with event %s for host %s, management server id is %d, %s", e, host, msId, e1.getMessage()));
        }
    }

    public boolean disconnectAgent(final HostVO host, final Status.Event e, final long msId) {
        host.setDisconnectedOn(new Date());
        if (e.equals(Status.Event.Remove)) {
            host.setGuid(null);
            host.setClusterId(null);
        }

        return agentStatusTransitTo(host, e, msId);
    }

    protected void disconnectWithoutInvestigation(final AgentAttache attache, final Status.Event event) {
        _executor.submit(new DisconnectTask(attache, event, false));
    }

    public void disconnectWithInvestigation(final AgentAttache attache, final Status.Event event) {
        _executor.submit(new DisconnectTask(attache, event, true));
    }

    protected boolean isHostOwnerSwitched(final long hostId) {
        final HostVO host = _hostDao.findById(hostId);
        if (host == null) {
            logger.warn("Can't find the host {}", hostId);
            return false;
        }
        return isHostOwnerSwitched(host);
    }

    protected boolean isHostOwnerSwitched(final HostVO host) {
        if (host.getStatus() == Status.Up && host.getManagementServerId() != null && host.getManagementServerId() != _nodeId) {
            return true;
        }
        return false;
    }

    private void disconnectInternal(final long hostId, final Status.Event event, final boolean investigate) {
        final AgentAttache attache = findAttache(hostId);

        if (attache != null) {
            if (!investigate) {
                disconnectWithoutInvestigation(attache, event);
            } else {
                disconnectWithInvestigation(attache, event);
            }
        } else {
            /* Agent is still in connecting process, don't allow to disconnect right away */
            if (tapLoadingAgents(hostId, TapAgentsAction.Contains)) {
                logger.info("Host {} is being loaded no disconnects needed.", hostId);
                return;
            }

            final HostVO host = _hostDao.findById(hostId);
            if (host != null && host.getRemoved() == null) {
                disconnectAgent(host, event, _nodeId);
            }
        }
    }

    @Override
    public void disconnectWithInvestigation(final long hostId, final Status.Event event) {
        disconnectInternal(hostId, event, true);
    }

    @Override
    public void disconnectWithoutInvestigation(final long hostId, final Status.Event event) {
        disconnectInternal(hostId, event, false);
    }

    @Override
    public boolean handleDirectConnectAgent(final Host host, final StartupCommand[] cmds, final ServerResource resource, final boolean forRebalance, boolean newHost) throws ConnectionException {
        AgentAttache attache;

        attache = createAttacheForDirectConnect(host, resource);
        final StartupAnswer[] answers = new StartupAnswer[cmds.length];
        for (int i = 0; i < answers.length; i++) {
            answers[i] = new StartupAnswer(cmds[i], attache.getId(), attache.getUuid(), attache.getName(), mgmtServiceConf.getPingInterval());
        }
        attache.process(answers);

        if (newHost) {
            notifyMonitorsOfNewlyAddedHost(host.getId());
        }

        attache = notifyMonitorsOfConnection(attache, cmds, forRebalance);

        return attache != null;
    }

    @Override
    public void pullAgentToMaintenance(final long hostId) {
        final AgentAttache attache = findAttache(hostId);
        if (attache != null) {
            attache.setMaintenanceMode(true);
            // Now cancel all of the commands except for the active one.
            attache.cancelAllCommands(Status.Disconnected, false);
        }
    }

    @Override
    public void pullAgentOutMaintenance(final long hostId) {
        final AgentAttache attache = findAttache(hostId);
        if (attache != null) {
            attache.setMaintenanceMode(false);
        }
    }

    public ScheduledExecutorService getDirectAgentPool() {
        return _directAgentExecutor;
    }

    public ScheduledExecutorService getCronJobPool() {
        return _cronJobExecutor;
    }

    public int getDirectAgentThreadCap() {
        return _directAgentThreadCap;
    }

    public Long getAgentPingTime(final long agentId) {
        return _pingMap.get(agentId);
    }

    public void pingBy(final long agentId) {
        // Update PingMap with the latest time if agent entry exists in the PingMap
        if (_pingMap.replace(agentId, InaccurateClock.getTimeInSeconds()) == null) {
            logger.info("PingMap for agent: {} ({}) will not be updated because agent is no longer in the PingMap", agentId, findAttache(agentId));
        }
    }

    protected class MonitorTask extends ManagedContextRunnable {
        @Override
        protected void runInContext() {
            logger.trace("Agent Monitor is started.");

            try {
                final List<Long> behindAgents = findAgentsBehindOnPing();
                for (final Long agentId : behindAgents) {
                    final QueryBuilder<HostVO> sc = QueryBuilder.create(HostVO.class);
                    sc.and(sc.entity().getId(), Op.EQ, agentId);
                    final HostVO h = sc.find();
                    if (h != null) {
                        final ResourceState resourceState = h.getResourceState();
                        if (resourceState == ResourceState.Disabled || resourceState == ResourceState.Maintenance) {
                            /*
                             * Host is in non-operation state, so no investigation and direct put agent to Disconnected
                             */
                            logger.debug("Ping timeout but agent {} is in resource state of {}, so no investigation", h, resourceState);
                            disconnectWithoutInvestigation(agentId, Event.ShutdownRequested);
                        } else {
                            final HostVO host = _hostDao.findById(agentId);
                            if (host != null
                                    && (host.getType() == Host.Type.ConsoleProxy || host.getType() == Host.Type.SecondaryStorageVM || host.getType() == Host.Type.SecondaryStorageCmdExecutor)) {

                                logger.warn("Disconnect agent for CPVM/SSVM due to physical connection close. host: {}", host);
                                disconnectWithoutInvestigation(agentId, Event.ShutdownRequested);
                            } else {
                                logger.debug("Ping timeout for agent {}, do investigation", h);
                                disconnectWithInvestigation(agentId, Event.PingTimeout);
                            }
                        }
                    }
                }

                final QueryBuilder<HostVO> sc = QueryBuilder.create(HostVO.class);
                sc.and(sc.entity().getResourceState(), Op.IN,
                        ResourceState.PrepareForMaintenance,
                        ResourceState.ErrorInPrepareForMaintenance);
                final List<HostVO> hosts = sc.list();

                for (final HostVO host : hosts) {
                    if (_resourceMgr.checkAndMaintain(host.getId())) {
                        final DataCenterVO dcVO = _dcDao.findById(host.getDataCenterId());
                        final HostPodVO podVO = _podDao.findById(host.getPodId());
                        final String hostDesc = "name: " + host.getName() + " (id:" + host.getId() + "), availability zone: " + dcVO.getName() + ", pod: " + podVO.getName();
                        _alertMgr.sendAlert(AlertManager.AlertType.ALERT_TYPE_HOST, host.getDataCenterId(), host.getPodId(), "Migration Complete for host " + hostDesc,
                                "Host [" + hostDesc + "] is ready for maintenance");
                    }
                }
            } catch (final Throwable th) {
                logger.error("Caught the following exception: ", th);
            }

            logger.trace("Agent Monitor is leaving the building!");
        }

        protected List<Long> findAgentsBehindOnPing() {
            final List<Long> agentsBehind = new ArrayList<>();
            final long cutoffTime = InaccurateClock.getTimeInSeconds() - mgmtServiceConf.getTimeout();
            for (final Map.Entry<Long, Long> entry : _pingMap.entrySet()) {
                if (entry.getValue() < cutoffTime) {
                    agentsBehind.add(entry.getKey());
                }
            }

            if (!agentsBehind.isEmpty()) {
                logger.info("Found the following agents behind on ping: {}", agentsBehind);
            }

            return agentsBehind;
        }
    }

    /** Stops in-flight work of jobs cancelled on this management server and acknowledges them. */
    protected class CancelledJobsCheckTask extends ManagedContextRunnable {
        @Override
        protected void runInContext() {
            try {
                final long now = System.currentTimeMillis();
                _cancelledJobs.values().removeIf(cancelled -> now - cancelled.since > CANCELLED_JOB_MEMORY_MS);

                for (final AsyncJobVO job : asyncJobManager.listCancelRequestedJobsExecutingOn(_nodeId)) {
                    // a work job's commands are keyed by the API job it runs for
                    final long key = commandKeyOf(job);
                    _cancelledJobs.computeIfAbsent(key, id -> new CancelledJob());
                    if (_jobToHostIdAndReqSequenceMap.containsKey(key) && !stopInFlightCommandsOfJob(key, now)) {
                        continue;
                    }
                    if (key == job.getId()) {
                        asyncJobManager.finalizeCancelledJob(job.getId());
                    }
                }

                // commands in flight here for a job cancelled on another server, keyed by that job
                for (final Long jobId : _jobToHostIdAndReqSequenceMap.keySet()) {
                    final CancelledJob known = _cancelledJobs.get(jobId);
                    if (known != null && (known.handedToWorker || now < known.retryAfter)) {
                        continue;
                    }
                    final AsyncJobVO job = asyncJobManager.getAsyncJob(jobId);
                    if (job != null && (job.isCancelRequested() || job.getStatus() == JobInfo.Status.CANCELLED)) {
                        stopInFlightCommandsOfJob(jobId, now);
                    }
                }
            } catch (final Throwable e) {
                logger.error("Unexpected exception in the cancelled jobs check task", e);
            }
        }
    }

    /** One attempt per retry interval, and none while another thread (the cancel API) is already stopping the job's commands. */
    protected boolean stopInFlightCommandsOfJob(final long jobId, final long now) {
        final CancelledJob cancelled = _cancelledJobs.computeIfAbsent(jobId, id -> new CancelledJob());
        if (cancelled.handedToWorker) {
            return true;
        }
        if (cancelled.attempting.get() || now < cancelled.retryAfter) {
            return false;
        }
        logger.info("Cancellation of job-{} was requested, stopping its in-flight commands", jobId);
        if (cancelJobExecutionHere(jobId, "Job was cancelled")) {
            return true;
        }
        cancelled.retryAfter = now + CANCEL_RETRY_MS;
        if (cancelled.refusals++ == 0) {
            logger.warn("Not every in-flight command of cancelled job-{} could be stopped; retrying every {} s", jobId, CANCEL_RETRY_MS / 1000);
        } else {
            logger.debug("Not every in-flight command of cancelled job-{} could be stopped; retry {}", jobId, cancelled.refusals);
        }
        return false;
    }

    @Override
    public boolean isJobCancelled(final Long jobId) {
        return jobId != null && _cancelledJobs.containsKey(jobId);
    }

    /** True once per job across the cluster: the worker that has not yet seen its cancellation is stopped at this command; the commands it then sends to undo its work pass. */
    protected boolean refusesCommandsOf(final Long jobId) {
        final CancelledJob cancelled = jobId == null ? null : _cancelledJobs.get(jobId);
        if (cancelled == null || cancelled.handedToWorker) {
            return false;
        }
        if (asyncJobManager.claimJobCancelDelivery(jobId)) {
            cancelled.handedToWorker = true;
            return true;
        }
        if (asyncJobManager.getCancellationReason(jobId) == null) {
            // withdrawn: the job runs on
            _cancelledJobs.remove(jobId);
        } else {
            // delivered through a command of the job on another server
            cancelled.handedToWorker = true;
        }
        return false;
    }

    static long commandKeyOf(final AsyncJobVO job) {
        if (StringUtils.isNotBlank(job.getRelated())) {
            try {
                return Long.parseLong(job.getRelated());
            } catch (final NumberFormatException ignored) {
                return job.getId();
            }
        }
        return job.getId();
    }

    @Override
    public void jobCancelWithdrawn(final long jobId) {
        _cancelledJobs.remove(jobId);
    }

    @Override
    public String checkJobCannotBeCancelled(final long jobId) {
        final Set<Pair<Long, Long>> inFlight = _jobToHostIdAndReqSequenceMap.get(jobId);
        if (CollectionUtils.isEmpty(inFlight)) {
            return null;
        }

        for (final Pair<Long, Long> request : inFlight) {
            final AgentAttache attache = findAttache(request.first());
            if (attache == null) {
                logger.debug("Agent {} for job-{} is no longer attached, treating sequence {} as not cancellable",
                        request.first(), jobId, request.second());
                return "host " + request.first() + " running its command is no longer connected";
            }
            if (attache.isExecutionFinished(request.second())) {
                // answered, its sender is just about to drop it from the map
                continue;
            }
            final String reason = attache.checkExecutionIsNotCancellable(request.second());
            if (reason != null) {
                logger.info("Job-{} cannot be cancelled, sequence {} on host {}: {}", jobId, request.second(), attache.getName(), reason);
                return reason + " (host " + attache.getName() + ")";
            }
        }
        return null;
    }

    @Override
    public boolean cancelJobExecution(final long jobId, final String reason) {
        return cancelJobExecutionHere(jobId, reason);
    }

    /** This server's part of the job: what the clustered manager asks of each peer. */
    protected boolean cancelJobExecutionHere(final long jobId, final String reason) {
        // mark first, so a worker that carries on to its next command is refused there
        final CancelledJob cancelled = _cancelledJobs.computeIfAbsent(jobId, id -> new CancelledJob());
        final Set<Pair<Long, Long>> inFlight = _jobToHostIdAndReqSequenceMap.get(jobId);
        if (CollectionUtils.isEmpty(inFlight)) {
            return true;
        }
        if (cancelled.handedToWorker || asyncJobManager.isJobCancelDelivered(jobId)) {
            // the worker already knows: what it has in flight now is its cleanup
            cancelled.handedToWorker = true;
            logger.debug("Job-{} already received its cancellation, leaving its commands in flight alone", jobId);
            return true;
        }

        cancelled.attempting.set(true);
        try {
            boolean allCancelled = true;
            for (final Pair<Long, Long> request : inFlight) {
                final AgentAttache attache = findAttache(request.first());
                if (attache == null) {
                    logger.debug("Agent {} for job-{} is no longer attached, cannot cancel sequence {}",
                            request.first(), jobId, request.second());
                    allCancelled = false;
                    continue;
                }
                if (attache.isExecutionFinished(request.second())) {
                    continue;
                }
                final String refusal = attache.checkExecutionIsNotCancellable(request.second());
                if (refusal != null) {
                    logger.info("Not cancelling sequence {} on host {} for job-{}, letting it run to completion: {}",
                            request.second(), request.first(), jobId, refusal);
                    allCancelled = false;
                    continue;
                }
                logger.debug("Cancelling sequence {} on host {} for job-{} ({})", request.second(), request.first(), jobId, reason);
                if (attache.cancelExecution(request.second(), reason)) {
                    cancelled.handedToWorker = true;
                    asyncJobManager.claimJobCancelDelivery(jobId);
                } else {
                    allCancelled = false;
                }
            }
            return allCancelled;
        } finally {
            cancelled.attempting.set(false);
        }
    }

    private AgentAttache findAttache(final Long hostId) {
        try {
            return getAttache(hostId);
        } catch (final AgentUnavailableException e) {
            return null;
        }
    }

    protected class AgentNewConnectionsMonitorTask extends ManagedContextRunnable {
        @Override
        protected void runInContext() {
            logger.trace("Agent New Connections Monitor is started.");
            final int cleanupTime = RemoteAgentNewConnectionsMonitorInterval.value();
            Set<Map.Entry<String, Long>> entrySet = newAgentConnections.entrySet();
            long cutOff = System.currentTimeMillis() - (cleanupTime * 1000L);
            List<String> expiredConnections = newAgentConnections.entrySet()
                    .stream()
                    .filter(e -> e.getValue() <= cutOff)
                    .map(Map.Entry::getKey)
                    .collect(Collectors.toList());
            logger.debug("Currently {} active new connections, of which {} have expired - {}",
                    entrySet.size(),
                    expiredConnections.size(),
                    StringUtils.join(expiredConnections));
            for (String connection : expiredConnections) {
                logger.trace("Cleaning up new agent connection for {}", connection);
                newAgentConnections.remove(connection);
            }
        }
    }

    protected class BehindOnPingListener implements Listener {
        @Override
        public boolean isRecurring() {
            return true;
        }

        @Override
        public boolean processAnswers(final long agentId, final long seq, final Answer[] answers) {
            return false;
        }

        @Override
        public boolean processCommands(final long agentId, final long seq, final Command[] commands) {
            final boolean processed = false;
            for (final Command cmd : commands) {
                if (cmd instanceof PingCommand) {
                    pingBy(agentId);
                }
            }
            return processed;
        }

        @Override
        public AgentControlAnswer processControlCommand(final long agentId, final AgentControlCommand cmd) {
            return null;
        }

        @Override
        public void processHostAdded(long hostId) {
        }

        @Override
        public void processConnect(final Host host, final StartupCommand cmd, final boolean forRebalance) {
            if (host.getType().equals(Host.Type.TrafficMonitor) || host.getType().equals(Host.Type.SecondaryStorage)) {
                return;
            }

            // NOTE: We don't use pingBy here because we're initiating.
            _pingMap.put(host.getId(), InaccurateClock.getTimeInSeconds());
        }

        @Override
        public boolean processDisconnect(final long agentId, final Status state) {
            _pingMap.remove(agentId);
            return true;
        }

        @Override
        public void processHostAboutToBeRemoved(long hostId) {
        }

        @Override
        public void processHostRemoved(long hostId, long clusterId) {
        }

        @Override
        public boolean processTimeout(final long agentId, final long seq) {
            return true;
        }

        @Override
        public int getTimeout() {
            return -1;
        }

    }

    @Override
    public String getConfigComponentName() {
        return AgentManager.class.getSimpleName();
    }

    @Override
    public ConfigKey<?>[] getConfigKeys() {
        return new ConfigKey<?>[]{CheckTxnBeforeSending, Workers, Port, Wait, AlertWait, DirectAgentLoadSize,
                DirectAgentPoolSize, DirectAgentThreadCap, EnableKVMAutoEnableDisable, ReadyCommandWait,
                GranularWaitTimeForCommands, RemoteAgentSslHandshakeTimeout, RemoteAgentMaxConcurrentNewConnections,
                RemoteAgentNewConnectionsMonitorInterval, KVMHostDiscoverySshPort, BackoffConfiguration,
                AgentHostStatusCheckDelay, AliveHostStatuses, PerformFullDisconnectOnAgentDisconnectEventBroadcast
        };
    }

    protected class SetHostParamsListener implements Listener {
        @Override
        public boolean isRecurring() {
            return false;
        }

        @Override
        public boolean processAnswers(final long agentId, final long seq, final Answer[] answers) {
            return false;
        }

        @Override
        public boolean processCommands(final long agentId, final long seq, final Command[] commands) {
            return false;
        }

        @Override
        public AgentControlAnswer processControlCommand(final long agentId, final AgentControlCommand cmd) {
            return null;
        }

        @Override
        public void processHostAdded(long hostId) {
        }

        @Override
        public void processConnect(final Host host, final StartupCommand cmd, final boolean forRebalance) {
            if (!(cmd instanceof StartupRoutingCommand) || cmd.isConnectionTransferred()) {
                return;
            }

            if (((StartupRoutingCommand)cmd).getHypervisorType() == HypervisorType.KVM || ((StartupRoutingCommand)cmd).getHypervisorType() == HypervisorType.LXC) {
                Map<String, String> params = new HashMap<>();
                params.put(Config.RouterAggregationCommandEachTimeout.toString(), _configDao.getValue(Config.RouterAggregationCommandEachTimeout.toString()));
                params.put(Config.MigrateWait.toString(), _configDao.getValue(Config.MigrateWait.toString()));
                params.put(NetworkOrchestrationService.TUNGSTEN_ENABLED.key(), String.valueOf(NetworkOrchestrationService.TUNGSTEN_ENABLED.valueIn(host.getDataCenterId())));
                params.put(ReconcileCommandService.ReconcileCommandsEnabled.key(), String.valueOf(_reconcileCommandsEnabled));

                    try {
                        SetHostParamsCommand cmds = new SetHostParamsCommand(params);
                        Commands c = new Commands(cmds);
                        send(host.getId(), c, this);
                    } catch (AgentUnavailableException e) {
                        logger.debug("Failed to send host params on host: {}", host);
                    }
                }
            }

        @Override
        public boolean processDisconnect(final long agentId, final Status state) {
            return true;
        }

        @Override
        public void processHostAboutToBeRemoved(long hostId) {
        }

        @Override
        public void processHostRemoved(long hostId, long clusterId) {
        }

        @Override
        public boolean processTimeout(final long agentId, final long seq) {
            return false;
        }

        @Override
        public int getTimeout() {
            return -1;
        }

    }

    protected class MsCache {

        private final Cache<String, Map<String, String>> msCache;
        private ManagementServerHostDao msHostDao;

        public MsCache(ManagementServerHostDao msHostDao, int cacheSize, int cacheDurationMin) {
            this.msHostDao = msHostDao;
            msCache = Caffeine.newBuilder()
                    .maximumSize(cacheSize)
                    .expireAfterWrite(Duration.ofMinutes(cacheDurationMin))
                    .build();
        }

        public String get(String ipAddress) {
            return msCache.get("msHosts", key -> {
                Map<String, String> msNamesByIp = new HashMap<>();
                for (ManagementServerHostVO msHost : msHostDao.listAllIncludingRemoved()) {
                    if (msHost.getServiceIP() != null) {
                        msNamesByIp.put(msHost.getServiceIP(), msHost.getName() != null ? msHost.getName() : "");
                    }
                }
                return msNamesByIp;
            }).get(ipAddress);
        }
    }

    protected Map<Long, List<Long>> getHostsPerZone() {
        List<HostVO> allHosts = _resourceMgr.listAllHostsInAllZonesByType(Host.Type.Routing);
        if (allHosts == null) {
            return null;
        }
        Map<Long, List<Long>> hostsByZone = new HashMap<>();
        for (HostVO host : allHosts) {
            if (host.getHypervisorType() == HypervisorType.KVM || host.getHypervisorType() == HypervisorType.LXC) {
                Long zoneId = host.getDataCenterId();
                List<Long> hostIds = hostsByZone.get(zoneId);
                if (hostIds == null) {
                    hostIds = new ArrayList<>();
                }
                hostIds.add(host.getId());
                hostsByZone.put(zoneId, hostIds);
            }
        }
        return hostsByZone;
    }

    private void sendCommandToAgents(Map<Long, List<Long>> hostsPerZone, Map<String, String> params) {
        SetHostParamsCommand cmds = new SetHostParamsCommand(params);
        for (Long zoneId : hostsPerZone.keySet()) {
            List<Long> hostIds = hostsPerZone.get(zoneId);
            for (Long hostId : hostIds) {
                Answer answer = easySend(hostId, cmds);
                if (answer == null || !answer.getResult()) {
                    logger.error("Error sending parameters to agent {} ({})", hostId, findAttache(hostId));
                }
            }
        }
    }

    @Override
    public void propagateChangeToAgents(Map<String, String> params) {
        if (params != null && ! params.isEmpty()) {
            logger.debug("Propagating changes on host parameters to the agents");
            Map<Long, List<Long>> hostsPerZone = getHostsPerZone();
            sendCommandToAgents(hostsPerZone, params);
        }
    }

    @Override
    public boolean transferDirectAgentsFromMS(String fromMsUuid, long fromMsId, long timeoutDurationInMs, boolean excludeHostsInMaintenance) {
        return true;
    }

    @Override
    public int getHostSshPort(HostVO host) {
        if (host == null) {
            return KVMHostDiscoverySshPort.value();
        }

        if (host.getHypervisorType() != HypervisorType.KVM) {
            return Host.DEFAULT_SSH_PORT;
        }

        _hostDao.loadDetails(host);
        String hostPort = host.getDetail(Host.HOST_SSH_PORT);
        if (StringUtils.isBlank(hostPort)) {
            return KVMHostDiscoverySshPort.valueIn(host.getClusterId());
        }

        return Integer.parseInt(hostPort);
    }

    @Override
    public Long getAsyncJobId() {
        Long jobId = null;
        final AsyncJobExecutionContext context = AsyncJobExecutionContext.getCurrent();
        if (context != null && context.getJob() != null) {
            AsyncJob job = context.getJob();
            if (StringUtils.isNotEmpty(job.getRelated())) {
                jobId = Long.parseLong(job.getRelated());
            } else {
                jobId = job.getId();
            }
        }
        return jobId;
    }

    private GlobalLock getHostJoinLock(Long hostId) {
        String lockName = getHostJoinLockName(hostId);
        logger.debug("Obtaining internal lock for {}", lockName);
        try {
            return GlobalLock.getInternLock(lockName);
        } finally {
            logger.debug("Obtained internal lock for {}", lockName);
        }
    }

    private String getHostJoinLockName(Long hostId) {
        return String.format("%s-%s", "Host-Join", hostId);
    }

    public boolean isReconcileCommandsEnabled(HypervisorType hypervisorType) {
        return _reconcileCommandsEnabled && ReconcileCommandService.SupportedHypervisorTypes.contains(hypervisorType);
    }

    public void updateReconcileCommandsIfNeeded(long requestSeq, Command[] commands, Command.State state) {
        if (!_reconcileCommandsEnabled) {
            return;
        }
        for (Command command: commands) {
            if (command.isReconcile()) {
                reconcileCommandService.updateReconcileCommand(requestSeq, command, null, state, null);
            }
        }
    }

    public Pair<Command.State, Answer> getStateAndAnswerOfReconcileCommand(long requestSeq, Command command) {
        ReconcileCommandVO reconcileCommandVO = reconcileCommandDao.findCommand(requestSeq, command.toString());
        if (reconcileCommandVO == null) {
            return null;
        }
        Command.State state = reconcileCommandVO.getStateByAgent();
        if (reconcileCommandVO.getAnswerName() == null || reconcileCommandVO.getAnswerInfo() == null) {
            return new Pair<>(state, null);
        }
        Answer answer = ReconcileCommandUtils.parseAnswerFromAnswerInfo(reconcileCommandVO.getAnswerName(), reconcileCommandVO.getAnswerInfo());
        return new Pair<>(state, answer);
    }

    public Integer getReconcileInterval() {
        return _reconcileCommandInterval;
    }
}
