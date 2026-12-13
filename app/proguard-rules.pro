# Room 的 consumer rules 已保留 RoomDatabase 子类；实体类在这里统一保留，
# 使类裁剪不依赖生成的 DAO 代码是否引用到每个字段。
-keep @androidx.room.Entity class *
