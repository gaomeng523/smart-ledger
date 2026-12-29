package com.smartledger.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 小票图片归属与账单绑定记录。
 */
@Data
@TableName("upload_file")
public class UploadFile {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String openid;

    /** 站内上传路径，与账单 imageUrl 对应 */
    private String filePath;

    private String originalName;

    private String contentType;

    /** 文件大小（字节），历史回填时可空 */
    private Long fileSize;

    private Long boundBillId;

    /** 0 未绑定，1 已绑定，2 已清理 */
    private Integer status;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
