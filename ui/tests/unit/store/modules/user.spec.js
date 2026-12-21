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

import { getAPI } from '@/api'
import store from '@/store'
import user from '@/store/modules/user'

jest.mock('@/api', () => ({
  getAPI: jest.fn(),
  postAPI: jest.fn(),
  login: jest.fn(),
  logout: jest.fn(),
  oauthlogin: jest.fn()
}))
jest.mock('@/store', () => ({ getters: {}, dispatch: jest.fn() }))
jest.mock('@/router', () => ({}))
jest.mock('@/vue-app', () => ({ vueProps: {} }))
jest.mock('@/locales', () => ({ i18n: { global: { t: (key) => key } } }))
jest.mock('@/utils/request', () => ({ axios: {} }))
jest.mock('ant-design-vue/es/message', () => ({}))
jest.mock('ant-design-vue/es/notification', () => ({}))

const ldapResponse = (count) => Promise.resolve({ ldapconfigurationresponse: { count } })

const updateConfiguration = async (userInfo, countsByQuery) => {
  store.getters.userInfo = userInfo
  getAPI.mockImplementation((api, params) => ldapResponse(countsByQuery(params)))
  const commit = jest.fn()
  await user.actions.UpdateConfiguration({ commit })
  return commit
}

describe('UpdateConfiguration sets isLdapEnabled', () => {
  beforeEach(() => {
    getAPI.mockReset()
  })

  it('counts any LDAP configuration for root admins', async () => {
    const commit = await updateConfiguration({ roletype: 'Admin', domainid: 'root' },
      (params) => (params.listall ? 1 : 0))

    expect(getAPI).toHaveBeenCalledTimes(1)
    expect(getAPI).toHaveBeenCalledWith('listLdapConfigurations', { listall: true })
    expect(commit).toHaveBeenCalledWith('SET_LDAP', true)
  })

  it('counts a configuration linked to the domain admin\'s own domain', async () => {
    const commit = await updateConfiguration({ roletype: 'DomainAdmin', domainid: 'd1' },
      (params) => (params.domainid === 'd1' ? 1 : 0))

    expect(getAPI).toHaveBeenCalledWith('listLdapConfigurations', {})
    expect(getAPI).toHaveBeenCalledWith('listLdapConfigurations', { domainid: 'd1' })
    expect(getAPI).not.toHaveBeenCalledWith('listLdapConfigurations', { listall: true })
    expect(commit).toHaveBeenCalledWith('SET_LDAP', true)
  })

  it('counts a global configuration for domain admins', async () => {
    const commit = await updateConfiguration({ roletype: 'DomainAdmin', domainid: 'd1' },
      (params) => (params.domainid === undefined ? 1 : 0))

    expect(commit).toHaveBeenCalledWith('SET_LDAP', true)
  })

  it('is false when there is neither a global nor an own-domain configuration', async () => {
    const commit = await updateConfiguration({ roletype: 'User', domainid: 'd2' }, () => 0)

    expect(commit).toHaveBeenCalledWith('SET_LDAP', false)
  })
})
