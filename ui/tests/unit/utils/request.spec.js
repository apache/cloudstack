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

import notification from 'ant-design-vue/es/notification'
import router from '@/router'
import store from '@/store'
import { axios } from '@/utils/request'
import { promptTwoFactorCode } from '@/utils/twoFactorPrompt'

jest.mock('ant-design-vue/es/notification', () => ({
  error: jest.fn(),
  warning: jest.fn(),
  warn: jest.fn()
}))
jest.mock('@/utils/twoFactorPrompt', () => ({
  promptTwoFactorCode: jest.fn()
}))
jest.mock('@/router', () => ({
  currentRoute: { value: { path: '/dashboard' } },
  push: jest.fn()
}))
jest.mock('@/store', () => ({
  getters: { countNotify: 0 },
  commit: jest.fn(),
  dispatch: jest.fn(() => Promise.resolve())
}))
jest.mock('@/locales', () => ({
  i18n: { global: { t: (key) => key } }
}))
jest.mock('@/vue-app', () => ({
  vueProps: { $localStorage: { get: () => null } }
}))

const unauthorizedAdapter = (config) => Promise.reject(Object.assign(new Error('Request failed with status code 401'), {
  config,
  isAxiosError: true,
  response: {
    status: 401,
    config,
    data: { listvirtualmachinesresponse: { errorcode: 401, errortext: 'unable to verify user credentials and/or request signature' } }
  }
}))

const callApi = () => axios.get('/client/api', {
  params: { command: 'listVirtualMachines' },
  adapter: unauthorizedAdapter
}).catch(() => {})

describe('utils > request.js', () => {
  beforeEach(() => {
    jest.clearAllMocks()
  })

  it('shows a session expired warning when the session times out', async () => {
    router.currentRoute.value.path = '/dashboard'
    await callApi()

    expect(notification.error).not.toHaveBeenCalled()
    expect(notification.warning).toHaveBeenCalledTimes(1)
    const shown = notification.warning.mock.calls[0][0]
    expect(shown.message).toBe('label.session.expired')
    expect(shown.description).toBe('message.session.expired')
    expect(shown.duration).toBeUndefined()
    expect(store.dispatch).toHaveBeenCalledWith('Logout')
  })

  it('shows nothing when already on the login page', async () => {
    router.currentRoute.value.path = '/user/login'
    await callApi()

    expect(notification.error).not.toHaveBeenCalled()
    expect(notification.warning).not.toHaveBeenCalled()
  })
})

describe('utils > request.js > two factor code', () => {
  const defaultAdapter = axios.defaults.adapter
  let requests

  beforeEach(() => {
    jest.clearAllMocks()
    requests = []
    axios.defaults.adapter = (config) => {
      requests.push(config)
      const code = new URLSearchParams(config.data || '').get('codefor2fa')
      if (code === '123456') {
        return Promise.resolve({ status: 200, data: 'ok', config })
      }
      const errortext = code ? 'invalid code' : 'code required'
      return Promise.reject(Object.assign(new Error('512'), {
        config,
        isAxiosError: true,
        response: { status: 512, config, data: { getuserkeysresponse: { errorcode: 512, errortext } } }
      }))
    }
  })

  afterEach(() => {
    axios.defaults.adapter = defaultAdapter
  })

  const getKeys = (config = {}) => axios({ url: '/', method: 'GET', params: { command: 'getUserKeys', id: '1' }, ...config })

  it('asks for the code until it is valid and sends it using POST', async () => {
    promptTwoFactorCode.mockResolvedValueOnce('000000').mockResolvedValueOnce('123456')

    expect(await getKeys()).toBe('ok')
    expect(promptTwoFactorCode.mock.calls).toEqual([[null], ['invalid code']])
    expect(requests).toHaveLength(3)
    expect(requests[2].method.toLowerCase()).toBe('post')
    expect(requests[2].params).toBeUndefined()
    const sent = new URLSearchParams(requests[2].data)
    expect(sent.get('command')).toBe('getUserKeys')
    expect(sent.get('id')).toBe('1')
  })

  it('rejects the request when the user cancels', async () => {
    promptTwoFactorCode.mockResolvedValueOnce(null)

    await expect(getKeys()).rejects.toThrow('512')
    expect(requests).toHaveLength(1)
  })

  it('does not ask for the code when told not to', async () => {
    await expect(getKeys({ skipTwoFactorPrompt: true })).rejects.toThrow('512')
    expect(promptTwoFactorCode).not.toHaveBeenCalled()
  })
})
