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
package org.apache.cloudstack.oauth2.dao;

import java.util.Date;

import org.apache.cloudstack.oauth2.vo.OauthVerifiedCodeVO;

import com.cloud.utils.db.GenericDaoBase;
import com.cloud.utils.db.SearchBuilder;
import com.cloud.utils.db.SearchCriteria;

public class OauthVerifiedCodeDaoImpl extends GenericDaoBase<OauthVerifiedCodeVO, Long> implements OauthVerifiedCodeDao {

    private final SearchBuilder<OauthVerifiedCodeVO> codeHashSearch;
    private final SearchBuilder<OauthVerifiedCodeVO> createdBeforeSearch;

    public OauthVerifiedCodeDaoImpl() {
        codeHashSearch = createSearchBuilder();
        codeHashSearch.and("codeHash", codeHashSearch.entity().getCodeHash(), SearchCriteria.Op.EQ);
        codeHashSearch.done();

        createdBeforeSearch = createSearchBuilder();
        createdBeforeSearch.and("created", createdBeforeSearch.entity().getCreated(), SearchCriteria.Op.LT);
        createdBeforeSearch.done();
    }

    @Override
    public OauthVerifiedCodeVO findByCodeHash(String codeHash) {
        SearchCriteria<OauthVerifiedCodeVO> sc = codeHashSearch.create();
        sc.setParameters("codeHash", codeHash);
        return findOneBy(sc);
    }

    @Override
    public int removeCreatedBefore(Date cutoff) {
        SearchCriteria<OauthVerifiedCodeVO> sc = createdBeforeSearch.create();
        sc.setParameters("created", cutoff);
        return expunge(sc);
    }
}
