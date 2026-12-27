/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.enjoyrent.rpc.v1;

import org.apache.dubbo.common.stream.StreamObserver;
import org.apache.dubbo.remoting.http12.HttpMethods;
import org.apache.dubbo.remoting.http12.rest.Mapping;
import org.apache.dubbo.rpc.stub.annotations.GRequest;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.concurrent.CompletableFuture;

public interface AgentTools extends org.apache.dubbo.rpc.model.DubboStub {

    String JAVA_SERVICE_NAME = "com.enjoyrent.rpc.v1.AgentTools";
    String SERVICE_NAME = "enjoy.v1.AgentTools";

    com.enjoyrent.rpc.v1.Readiness ready(com.enjoyrent.rpc.v1.Challenge request);

    CompletableFuture<com.enjoyrent.rpc.v1.Readiness> readyAsync(com.enjoyrent.rpc.v1.Challenge request);

    com.enjoyrent.rpc.v1.ToolReply read(com.enjoyrent.rpc.v1.ToolCall request);

    CompletableFuture<com.enjoyrent.rpc.v1.ToolReply> readAsync(com.enjoyrent.rpc.v1.ToolCall request);

    com.enjoyrent.rpc.v1.ToolReply submit(com.enjoyrent.rpc.v1.ToolCall request);

    CompletableFuture<com.enjoyrent.rpc.v1.ToolReply> submitAsync(com.enjoyrent.rpc.v1.ToolCall request);
}
