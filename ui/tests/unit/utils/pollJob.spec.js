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

import { message, notification } from 'ant-design-vue'
import { getAPI } from '@/api'
import store from '@/store'
import { pollJobPlugin } from '@/utils/plugins'

jest.mock('@/api', () => ({ getAPI: jest.fn() }))
jest.mock('@/store', () => ({
  getters: { countNotify: 0, headerNotices: [] },
  commit: jest.fn(),
  dispatch: jest.fn()
}))
jest.mock('@/locales', () => ({ i18n: { global: { t: key => key } } }))
jest.mock('@/config/eventBus', () => ({ on: jest.fn(), emit: jest.fn() }))
jest.mock('@/utils/request', () => ({ sourceToken: { isCancel: error => error.cancelled } }))

const jobId = 'first'
const other = { key: 'second', status: 'progress' }
const response = jobstatus => ({ queryasyncjobresultresponse: { jobstatus, jobresult: { errortext: 'Failed' } } })

describe('job progress messages', () => {
  let vm

  beforeEach(() => {
    jest.clearAllMocks()
    jest.useFakeTimers()
    jest.spyOn(console, 'error').mockImplementation(() => {})
    jest.spyOn(message, 'loading').mockImplementation(() => {})
    jest.spyOn(message, 'success').mockImplementation(() => {})
    jest.spyOn(message, 'error').mockImplementation(() => {})
    jest.spyOn(message, 'destroy').mockImplementation(() => {})
    jest.spyOn(notification, 'error').mockImplementation(() => {})
    store.getters.headerNotices = [{ key: jobId, status: 'progress' }, other]
    vm = {
      $router: { currentRoute: { value: { path: '/vm' } } },
      $toLocaleError: text => text
    }
    pollJobPlugin.install({ config: { globalProperties: vm } })
  })

  afterEach(() => {
    jest.restoreAllMocks()
    jest.useRealTimers()
  })

  const startJob = async (options = {}) => {
    getAPI.mockResolvedValueOnce(response(0))
    vm.$pollJob({ jobId, title: 'Deploy instance', ...options })
    await Promise.resolve()
    expect(message.loading).toHaveBeenCalledWith(expect.objectContaining({ key: jobId, duration: 0 }))
    expect(message.destroy).not.toHaveBeenCalled()
  }

  it.each([true, false])('clears only the interrupted job when polling stops (cancelled: %s)', async cancelled => {
    const catchMethod = jest.fn()
    await startJob({ catchMethod })
    getAPI.mockRejectedValueOnce({ cancelled })
    jest.runOnlyPendingTimers()
    await Promise.resolve()
    await Promise.resolve()

    expect(message.destroy).toHaveBeenCalledTimes(1)
    expect(message.destroy).toHaveBeenCalledWith(jobId)
    expect(store.commit).toHaveBeenCalledWith('SET_HEADER_NOTICES', [other])
    expect(notification.error).toHaveBeenCalledTimes(cancelled ? 0 : 1)
    expect(catchMethod).toHaveBeenCalledTimes(1)
  })

  it('keeps an already completed notice if another poll for the same job is cancelled', async () => {
    await startJob()
    store.getters.headerNotices = [{ key: jobId, status: 'done' }, other]
    getAPI.mockRejectedValueOnce({ cancelled: true })
    jest.runOnlyPendingTimers()
    await Promise.resolve()
    await Promise.resolve()

    expect(store.commit).not.toHaveBeenCalled()
    expect(notification.error).not.toHaveBeenCalled()
  })

  it('closes the loading message for a failed bulk job without an extra toast', async () => {
    await startJob({ bulkAction: true })
    getAPI.mockResolvedValueOnce(response(2))
    jest.runOnlyPendingTimers()
    await Promise.resolve()

    expect(message.destroy).toHaveBeenCalledTimes(1)
    expect(message.destroy).toHaveBeenCalledWith(jobId)
    expect(message.error).not.toHaveBeenCalled()
    expect(store.dispatch).toHaveBeenCalledWith('AddHeaderNotice', expect.objectContaining({ key: jobId, status: 'failed' }))
  })

  it('replaces progress with a timed success message on completion', async () => {
    await startJob()
    getAPI.mockResolvedValueOnce(response(1))
    jest.runOnlyPendingTimers()
    await Promise.resolve()

    expect(message.success).toHaveBeenCalledWith(expect.objectContaining({ key: jobId, duration: 2 }))
    expect(store.dispatch).toHaveBeenCalledWith('AddHeaderNotice', expect.objectContaining({ key: jobId, status: 'done' }))
  })
})
