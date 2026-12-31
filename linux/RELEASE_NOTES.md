基于 [FreeFerry](https://github.com/freeferry/freeferry-proxy) 的非官方 Linux 版（GPL-3.0），源码就是本仓库。

安装：

```sh
sudo dpkg -i ferryman_*_amd64.deb
ferryman serve    # 前台运行
ferryman open     # 打开网页界面，添加订阅、选节点、点连接
```

开机自动连接：`systemctl --user enable --now ferryman`。说明见 `linux/README.md`。
