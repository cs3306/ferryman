// 内核由 kernel/build.sh 编成 aar，这里只负责把它交给别的模块
configurations.maybeCreate("default")
artifacts.add("default", file("out/kernel.aar"))
