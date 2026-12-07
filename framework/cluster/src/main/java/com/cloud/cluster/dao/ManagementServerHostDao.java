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
package com.cloud.cluster.dao;

import java.util.Date;
import java.util.List;

import org.apache.cloudstack.management.ManagementServerHost;
import org.apache.cloudstack.management.ManagementServerHost.State;
import com.cloud.cluster.ManagementServerHostVO;
import com.cloud.utils.db.Filter;
import com.cloud.utils.db.GenericDao;

public interface ManagementServerHostDao extends GenericDao<ManagementServerHostVO, Long> {
    @Override
    boolean remove(Long id);

    ManagementServerHostVO findByMsid(long msid);

    int increaseAlertCount(long id);

    void update(long id, long runid, String name, String version, String serviceIP, int servicePort, Date lastUpdate, ManagementServerHost.State state);

    void update(long id, long runid, Date lastUpdate);

    boolean updateState(long id, ManagementServerHost.State newState);

    List<ManagementServerHostVO> getActiveList(Date cutTime);

    List<ManagementServerHostVO> getInactiveList(Date cutTime);

    void invalidateRunSession(long id, long runid);

    void update(long id, long runId, State state, Date lastUpdate);

    List<ManagementServerHostVO> listBy(ManagementServerHost.State... states);

    List<String> listNonUpStateMsIPs();

    /**
     * Marks stale Down records at the same IP as removed while preserving their history
     * Leaves records with a recent Up report from another management server untouched
     */
    int removeStaleDuplicates(long currentMsid, String serviceIp, Date cutTime);

    /**
     * Lists msids for which hosts are orphaned, i.e. msids that hosts refer as their owning ms whilst no mshost entry exists with those msids
     *
     * @return a list of non existing MS IDs
     */
    List<Long> listOrphanMsids();

    ManagementServerHostVO findOneInUpState(Filter filter);

    ManagementServerHostVO findOneByLongestRuntime();
}
