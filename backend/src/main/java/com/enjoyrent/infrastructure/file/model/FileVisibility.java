package com.enjoyrent.infrastructure.file.model;

/**
 * 文件访问分类枚举，定义PUBLIC和PRIVATE两种分类。
 * 供文件用途映射和读取授权使用：公开内容可匿名读取，私有内容须由文件服务校验上传者或管理员身份。
 */
public enum FileVisibility {
    PUBLIC, PRIVATE
}
