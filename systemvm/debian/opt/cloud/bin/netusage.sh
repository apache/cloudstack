#!/usr/bin/env bash
# Licensed to the Apache Software Foundation (ASF) under one
# or more contributor license agreements.  See the NOTICE file
# distributed with this work for additional information
# regarding copyright ownership.  The ASF licenses this file
# to you under the Apache License, Version 2.0 (the
# "License"); you may not use this file except in compliance
# with the License.  You may obtain a copy of the License at
#
#   http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing,
# software distributed under the License is distributed on an
# "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
# KIND, either express or implied.  See the License for the
# specific language governing permissions and limitations
# under the License.



# netusage.sh -- create iptable rules to gather network stats, running within DomR

source /root/func.sh
source /opt/cloud/bin/vpc_func.sh

lock="biglock"
locked=$(getLockFile $lock)
if [ "$locked" != "1" ]
then
    exit 1
fi

usage() {
  printf "Usage: %s -[c|g|r] [-[a|d] <public interface>] [-l] <public IP>\n" $(basename $0)  >&2
}

get_usage () {
  if [ $1 ];then
    chain=NETWORK_STATS_$1
  else
    chain=NETWORK_STATS
  fi
  getStatsBytes $chain
}

reset_usage () {
  resetStats NETWORK_STATS
}

#set -x

cflag=
gflag=
rflag=
lflag=
iflag=
aflag=
dflag=

while getopts 'cgria:d:l:' OPTION
do
  case $OPTION in
  c)	cflag=1
		;;
  g)	gflag=1
		;;
  r)	rflag=1
		;;
  l)    lflag=1
        publicIp="$OPTARG"
        ;;
  a)    aflag=1
        publicIf="$OPTARG"
        ;;
  d)    dflag=1
        publicIf="$OPTARG"
        ;;
  i)    #Do nothing, since it's parameter for host script
        ;;
  ?)	usage
                unlock_exit 2 $lock $locked
		;;
  esac
done

if [ "$cflag" == "1" ]
then
  unlock_exit 0 $lock $locked
fi

if [ "$gflag" == "1" ]
then
  if [ "$lflag" == "1" ]
  then
    #get usage of a specific public interface
    ethDev=$(getEthByIp $publicIp)
    get_usage $ethDev
  else
    get_usage
  fi
  unlock_exit $? $lock $locked
fi

if [ "$rflag" == "1" ]
then
  reset_usage
  unlock_exit $? $lock $locked
fi

if [ "$aflag" == "1" ] || [ "$dflag" == "1" ]
then
  unlock_exit 0 $lock $locked
fi

unlock_exit 0 $lock $locked
