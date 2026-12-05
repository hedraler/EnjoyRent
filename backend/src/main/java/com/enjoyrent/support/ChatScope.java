package com.enjoyrent.support;

import com.enjoyrent.common.security.BusinessActor;
import static com.enjoyrent.common.business.BusinessRules.bad;

/** 工作区资格由安全链验证，租客与创作者共用个人通信身份。 */
public enum ChatScope {
    PERSONAL, OWNER;

    public static final String HEADER = "X-Chat-Workspace";

    public static ChatScope workspace(String workspace, BusinessActor actor) {
        if (workspace == null) return PERSONAL;
        return switch (workspace) {
            case "PERSONAL" -> PERSONAL;
            case "TENANT" -> { actor.require("TENANT"); yield PERSONAL; }
            case "CREATOR" -> { actor.require("CREATOR"); yield PERSONAL; }
            case "OWNER" -> { actor.require("OWNER"); yield OWNER; }
            default -> throw bad("会话工作区不合法");
        };
    }

    public void authorize(BusinessActor actor) {
        if (this == OWNER) actor.require("OWNER");
    }
}
