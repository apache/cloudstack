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

import ObjectStoreBrowser from '@/components/view/ObjectStoreBrowser'

jest.mock('minio', () => ({}))
jest.mock('@/components/view/InfoCard', () => ({}))
jest.mock('@/components/widgets/TooltipButton', () => ({}))
jest.mock('@/components/widgets/TooltipLabel', () => ({}))
jest.mock('@/components/KeyValuePairInput', () => ({}))

function browser () {
  return {
    ...ObjectStoreBrowser.methods,
    uploadDirectory: ' reports ',
    browserPath: 'reports/',
    uploadFileList: [],
    uploadMetaData: { team: 'accounts' },
    listObjects: jest.fn(),
    asyncUploadFile: jest.fn().mockResolvedValue(undefined)
  }
}

describe('bucket uploads', () => {
  it('keeps identically named files from separate folders under the selected prefix', async () => {
    const vm = browser()
    const first = { name: 'data.csv', webkitRelativePath: 'year/jan/data.csv' }
    const second = { name: 'data.csv', webkitRelativePath: 'year/feb/data.csv' }
    vm.beforeUpload(first)
    vm.beforeUpload(second)
    await vm.uploadFiles()
    expect(vm.asyncUploadFile).toHaveBeenCalledWith(first, 'reports/year/jan/data.csv')
    expect(vm.asyncUploadFile).toHaveBeenCalledWith(second, 'reports/year/feb/data.csv')
    expect(vm.listObjects).toHaveBeenCalledTimes(1)
  })

  it('uses the file name for ordinary uploads at the bucket root', async () => {
    const vm = browser()
    vm.uploadDirectory = ''
    const file = { name: 'data.csv', webkitRelativePath: '' }
    vm.beforeUpload(file)
    await vm.uploadFiles()
    expect(vm.asyncUploadFile).toHaveBeenCalledWith(file, 'data.csv')
  })

  it('omits removed files without dropping a sibling with the same name', async () => {
    const vm = browser()
    vm.uploadDirectory = 'archive/'
    const file = { uid: '1', name: 'data.csv', webkitRelativePath: 'a/data.csv' }
    vm.beforeUpload(file)
    vm.beforeUpload({ uid: '2', name: 'data.csv', webkitRelativePath: 'b/data.csv' })
    vm.removeUpload({ uid: '2' })
    await vm.uploadFiles()
    expect(vm.asyncUploadFile).toHaveBeenCalledTimes(1)
    expect(vm.asyncUploadFile).toHaveBeenCalledWith(file, 'archive/a/data.csv')
  })

  it('continues after a failure and clears the selection before reopening', async () => {
    const vm = browser()
    vm.asyncUploadFile.mockRejectedValueOnce(new Error('upload failed'))
    for (let i = 0; i < 6; i++) {
      vm.beforeUpload({ name: String(i), webkitRelativePath: 'folder/' + i })
    }
    await vm.uploadFiles()
    expect(vm.asyncUploadFile).toHaveBeenCalledTimes(6)
    expect(vm.uploadFileList).toEqual([])
    expect(vm.uploadMetaData).toEqual({})
    expect(vm.listObjects).toHaveBeenCalledTimes(1)
  })

  it('passes the relative path, content type and metadata to the bucket client', async () => {
    const putObject = jest.fn((bucket, name, buffer, size, metadata, done) => done())
    const vm = {
      ...browser(),
      asyncUploadFile: ObjectStoreBrowser.methods.asyncUploadFile,
      client: { putObject },
      resource: { name: 'bucket' },
      $notification: { success: jest.fn(), error: jest.fn() },
      $t: key => key
    }
    vm.beforeUpload({
      name: 'report.csv',
      webkitRelativePath: '2026/report.csv',
      type: 'text/csv',
      size: 2,
      arrayBuffer: async () => new Uint8Array([65, 66]).buffer
    })
    vm.beforeUpload({ name: 'missing', arrayBuffer: async () => { throw new Error('read failed') } })
    await vm.uploadFiles()
    expect(putObject).toHaveBeenCalledWith('bucket', 'reports/2026/report.csv', Buffer.from('AB'), 2,
      { team: 'accounts', 'Content-Type': 'text/csv' }, expect.any(Function))
    expect(vm.$notification.error).toHaveBeenCalledTimes(1)
    expect(vm.$notification.success).toHaveBeenCalledTimes(1)
    expect(vm.uploading).toBe(false)
  })
})
