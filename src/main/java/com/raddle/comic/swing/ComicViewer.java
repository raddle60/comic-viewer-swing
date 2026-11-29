package com.raddle.comic.swing;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.EventQueue;
import java.awt.Font;
import java.awt.Frame;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Image;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionAdapter;
import java.awt.event.MouseWheelEvent;
import java.awt.event.MouseWheelListener;
import java.io.File;
import java.io.IOException;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JProgressBar;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.UIManager;
import javax.swing.event.MenuEvent;
import javax.swing.event.MenuListener;

import org.apache.commons.io.FilenameUtils;
import org.apache.commons.lang3.StringUtils;
import org.mozilla.javascript.Context;
import org.slf4j.LoggerFactory;

import com.raddle.comic.LogWrapper;
import com.raddle.comic.RecentViewHelper;
import com.raddle.comic.RecentViewInfo;
import com.raddle.comic.ViewConfigHelper;
import com.raddle.comic.engine.ChannelInfo;
import com.raddle.comic.engine.ComicInfo;
import com.raddle.comic.engine.ComicPluginEngine;
import com.raddle.comic.engine.HttpHelper;
import com.raddle.comic.engine.PageInfo;
import com.raddle.comic.engine.SectionInfo;

public class ComicViewer {
	static {
		try {
			UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
		} catch (Exception e) {
		}
	}
	private static LogWrapper logger = new LogWrapper(LoggerFactory.getLogger(ComicViewer.class));
	private JFrame frame;
	private JPanel picPane;
	private Point pressedPoint;
	private Point picStartPoint = new Point();
	private OpenComicDialog openComicDialog = new OpenComicDialog();
	private Image complexImage;
	private ComicPluginEngine picEngine;
	private Map<Integer, PageInfo> pageMap = new HashMap<Integer, PageInfo>();
	private List<SectionInfo> sectionList;
	private String comicId;
	private String comicName;
	private String sectionId;
	private String sectionName;
	private ChannelInfo channelInfo;
	private Integer pageNo;
	private boolean loading = false;
	private boolean isFullScreen = false;
	private JMenuBar menuBar;
	private JMenuItem mntmNewMenuItem;
	private JMenu recentViewmenu;
	private JMenu menu_1;
	private JMenuItem menuItem_1;
	private JMenu menu_2;
	private JMenuItem menuItem_2;
	private JCheckBoxMenuItem continueViewItem;
	/** 连续显示时加载页面图片 */
	private final ContinuousScrollModel.PageLoader continuePageLoader = new ContinuousScrollModel.PageLoader() {
		@Override
		public boolean isCached(int pageNo) {
			PageInfo pageInfo = pageMap.get(pageNo);
			if (pageInfo == null) {
				return false;
			}
			try {
				return getLocalFile(pageInfo).exists();
			} catch (Exception e) {
				return false;
			}
		}

		@Override
		public Image load(int pageNo) throws Exception {
			PageInfo pageInfo = pageMap.get(pageNo);
			if (pageInfo == null) {
				throw new IOException("没有第" + pageNo + "页的图片信息");
			}
			try {
				Image image = loadImage(pageInfo, false);
				if (image == null) {
					// 抛出去让模型记下失败，不然会一直重试
					throw new IOException("图片下载失败");
				}
				return image;
			} catch (IOException e) {
				logger.log(e.getMessage(), e);
				throw e;
			} catch (Exception e) {
				logger.log(e.getMessage(), e);
				throw new IOException(e.getMessage(), e);
			}
		}
	};

	/**
	 * 新建连续显示的模型，把回调都挂上。
	 *
	 * @param pageCount 本章有多少页
	 * @return 建好的模型
	 */
	private ContinuousScrollModel newContinueModel(int pageCount) {
		ContinuousScrollModel model = new ContinuousScrollModel(pageCount, continuePageLoader, new Runnable() {
			@Override
			public void run() {
				// 页在后台加载好了，重画一下，不然要等下次滚动才看到
				EventQueue.invokeLater(new Runnable() {
					@Override
					public void run() {
						// 之前滚过去但没滚到的那段距离，平滑地补上，
						// 不然页一下载好画面就突然跳一下
						int pending = continueModel.takePendingApply();
						if (pending != 0) {
							smoothScroll(pending);
						}
						updateContinueTitle();
						picPane.repaint();
					}
				});
			}
		});
		// 某一页连续下载失败多次，问用户要不要跳过
		model.setDownloadFailedListener(new ContinuousScrollModel.DownloadFailedListener() {
			@Override
            public void onDownloadFailed(int pageNo, int failedCount) {
				ComicViewer.this.onDownloadFailed(pageNo, failedCount);
			}
		});
		return model;
	}

	/** 连续显示的滚动模型 */
	private ContinuousScrollModel continueModel = newContinueModel(0);
	private JCheckBoxMenuItem suiteWidthMenuItem;
	private JCheckBoxMenuItem seamlessViewItem;
	private JCheckBoxMenuItem continuousDownloadItem;
	/** 图片缩放比例，100是原图大小 */
	private int zoomPercent = 100;
	/** 单页模式下原图，缩放后的图片从这里算出来 */
	private Image originImage;
	private Map<String,ComicUpdate> comicUpdate = new HashMap<String, ComicUpdate>();
	/** 章末已经处理过了（换过章或者换失败了），位置动了才重新处理 */
	private boolean nextChapterHandled = false;
	/** 窗口标题的各个部分，改哪一部分由各处自己管，最后统一拼出来显示 */
	private final WindowTitle title = new WindowTitle();
	/** 用户选择跳过的页，这些页用 not found 的图代替，不再去远程下载 */
	private final Set<Integer> skippedPages = ConcurrentHashMap.newKeySet();
	/** 正在问用户要不要跳过的页，别重复弹框 */
	private final Set<Integer> askingSkipPages = ConcurrentHashMap.newKeySet();
	/** 标题上"正在做的事"的状态 */
	private static final String STATUS_LOADING = "loading";
	private static final String STATUS_CHANGING_PAGE = "正在翻页";
	/** 滚轮一格滚动的距离 */
	private static final int WHEEL_SCROLL_DISTANCE = 150;
	/** 页码离图片右边留的间隙 */
	private static final int PAGE_RIGHT_GAP = 10;
	/** 平滑滚动时每一帧最多移动多少像素 */
	private static final int SMOOTH_SCROLL_SPEED = 40;
	/** 平滑滚动还没走完的距离 */
	private int smoothScrollTarget = 0;
	/** 平滑滚动的动画定时器 */
	private javax.swing.Timer smoothScrollTimer;

	/**
	 * Launch the application.
	 */
	public static void main(String[] args) {
		EventQueue.invokeLater(new Runnable() {
			@Override
			public void run() {
				try {
					final ComicViewer window = new ComicViewer();
					window.frame.setVisible(true);
				} catch (Exception e) {
					e.printStackTrace();
				}
			}
		});
	}

	/**
	 * Create the application.
	 */
	public ComicViewer() {
		createFrame();
		// 打开漫画的对话框里下载后续章节的进度，显示在窗口标题上
		openComicDialog.setDownloadProgressListener(new OpenComicDialog.DownloadProgressListener() {
			@Override
			public void onDownloadProgress(String progress) {
				title.setChapterDownloadProgress(progress);
				refreshTitle();
			}
		});
	}

	/**
	 * Initialize the contents of the frame.
	 */
	private void createFrame() {
		frame = new JFrame();
		frame.setBounds(100, 100, 651, 467);
		frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
		frame.setExtendedState(Frame.MAXIMIZED_BOTH);

		menuBar = new JMenuBar();
		frame.setJMenuBar(menuBar);

		JMenu menu = new JMenu("文件");
		menuBar.add(menu);

		JMenuItem menuItem = new JMenuItem("打开");
		menuItem.addActionListener(new ActionListener() {
			@Override
			public void actionPerformed(ActionEvent e) {
				openComicDialog.setModal(true);
				openComicDialog.setVisible(true);
				openComic();
			}
		});
		menu.add(menuItem);

		recentViewmenu = new JMenu("最近打开");
		recentViewmenu.addMenuListener(new MenuListener() {
			@Override
			public void menuCanceled(MenuEvent e) {
			}

			@Override
			public void menuDeselected(MenuEvent e) {
			}

			@Override
			public void menuSelected(MenuEvent e) {
				refreshRecentViewMenu();
			}
		});
		menu.add(recentViewmenu);

		mntmNewMenuItem = new JMenuItem("退出");
		mntmNewMenuItem.addActionListener(new ActionListener() {
			@Override
			public void actionPerformed(ActionEvent e) {
				System.exit(1);
			}
		});
		menu.add(mntmNewMenuItem);

		menu_2 = new JMenu("查看");
		menuBar.add(menu_2);

		menuItem_2 = new JMenuItem("跳转到...");
		menuItem_2.addActionListener(new ActionListener() {
			@Override
			public void actionPerformed(ActionEvent e) {
				gotoPage();
			}
		});
		menu_2.add(menuItem_2);

		continueViewItem = new JCheckBoxMenuItem("连续显示");
		continueViewItem.addActionListener(new ActionListener() {
			@Override
			public void actionPerformed(ActionEvent e) {
				ViewConfigHelper.setContinueView(continueViewItem.isSelected());
				showImage(true);
			}
		});
		continueViewItem.setSelected(ViewConfigHelper.getIsContinueView());
		menu_2.add(continueViewItem);

		seamlessViewItem = new JCheckBoxMenuItem("无缝显示");
		seamlessViewItem.addActionListener(new ActionListener() {
			@Override
			public void actionPerformed(ActionEvent e) {
				ViewConfigHelper.setSeamlessView(seamlessViewItem.isSelected());
				continueModel.setSeamless(seamlessViewItem.isSelected());
				if (continueViewItem.isSelected() && pageMap.size() > 0) {
					picPane.repaint();
				}
			}
		});
		seamlessViewItem.setSelected(ViewConfigHelper.getIsSeamlessView());
		continueModel.setSeamless(seamlessViewItem.isSelected());
		menu_2.add(seamlessViewItem);

		continuousDownloadItem = new JCheckBoxMenuItem("连续下载");
		continuousDownloadItem.addActionListener(new ActionListener() {
			@Override
			public void actionPerformed(ActionEvent e) {
				ViewConfigHelper.setContinuousDownload(continuousDownloadItem.isSelected());
				continueModel.setContinuousDownload(continuousDownloadItem.isSelected());
				updateContinueTitle();
			}
		});
		continuousDownloadItem.setSelected(ViewConfigHelper.getIsContinuousDownload());
		continueModel.setContinuousDownload(continuousDownloadItem.isSelected());
		menu_2.add(continuousDownloadItem);
		
		JMenu zoomMenu = new JMenu("缩放");
		ButtonGroup zoomGroup = new ButtonGroup();
		zoomPercent = ViewConfigHelper.getZoomPercent();
		// 150%放最上面，往下依次减小
		for (int percent : new int[] { 150, 125, 100, 75, 50, 25, 0 }) {
			final int zoom = percent;
			JRadioButtonMenuItem zoomItem = new JRadioButtonMenuItem(percent + "%");
			zoomItem.addActionListener(new ActionListener() {
				@Override
				public void actionPerformed(ActionEvent e) {
					ViewConfigHelper.setZoomPercent(zoom);
					zoomPercent = zoom;
					applyZoom();
				}
			});
			zoomItem.setSelected(percent == zoomPercent);
			zoomGroup.add(zoomItem);
			zoomMenu.add(zoomItem);
		}
		menu_2.add(zoomMenu);

		suiteWidthMenuItem = new JCheckBoxMenuItem("适合高度");
		suiteWidthMenuItem.addActionListener(new ActionListener() {
			@Override
			public void actionPerformed(ActionEvent e) {
				ViewConfigHelper.setFitHeigthView(suiteWidthMenuItem.isSelected());
				applyZoom();
			}
		});
		suiteWidthMenuItem.setSelected(ViewConfigHelper.getIsFitHeigthView());
		menu_2.add(suiteWidthMenuItem);

		menu_1 = new JMenu("帮助");
		menuBar.add(menu_1);

		menuItem_1 = new JMenuItem("操作说明");
		menuItem_1.addActionListener(new ActionListener() {
			@Override
			public void actionPerformed(ActionEvent e) {
				JOptionPane.showMessageDialog(null, "上下箭头，空格，回车，左键和右键点击自动滚屏。鼠标拖拽，移动图片\n" + "Ctrl+上下左右箭头移动图片\n" + "左右箭头，PageUp和PageDown翻页\n"
						+ "Home第一页End最后一页\n" + "Ctrl+Enter全屏，Esc推出全屏");
			}
		});
		menu_1.add(menuItem_1);
		frame.getContentPane().setLayout(new BorderLayout(0, 0));

		picPane = new JPanel() {
			private static final long serialVersionUID = 1L;

			@Override
			public void paint(Graphics g) {
				g.setColor(Color.BLACK);
				g.fillRect(0, 0, this.getWidth(), this.getHeight());
				if (continueViewItem.isSelected() && pageMap.size() > 0) {
					// 连续显示：一页一页直接画，位置由滚动模型算好
					paintContinueView(g);
				} else if (complexImage != null) {
					g.drawImage(complexImage, picStartPoint.x, picStartPoint.y, this);
					// 全屏显示页
					if (isFullScreen) {
						g.setXORMode(Color.WHITE);
                        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 15));
						drawPageNo(g, pageNo + "/" + pageMap.size(), this.getWidth(), this.getHeight() - 10);
						g.drawString(StringUtils.defaultString(sectionName, sectionId), 20, this.getHeight() - 10);
					}
				}
			}

		};
		frame.addKeyListener(new KeyAdapter() {
			@Override
			public void keyPressed(KeyEvent e) {
				int interval = 30;
				boolean isContinue = continueViewItem.isSelected() && pageMap.size() > 0;
				if (e.isControlDown() && e.getKeyCode() == KeyEvent.VK_UP) {
					// 连续显示时纵向由滚动模型管，否则直接改偏移会和模型打架
					if (isContinue) {
						scrollContinue(0 - interval);
					} else {
						movePic(0, interval);
					}
					picPane.repaint();
				} else if (e.isControlDown() && e.getKeyCode() == KeyEvent.VK_DOWN) {
					if (isContinue) {
						scrollContinue(interval);
					} else {
						movePic(0, 0 - interval);
					}
					picPane.repaint();
				} else if (e.isControlDown() && e.getKeyCode() == KeyEvent.VK_LEFT) {
					if (isContinue) {
						movePicHorizontalContinue(interval);
					} else {
						movePicHorizontal(interval);
					}
					picPane.repaint();
				} else if (e.isControlDown() && e.getKeyCode() == KeyEvent.VK_RIGHT) {
					if (isContinue) {
						movePicHorizontalContinue(0 - interval);
					} else {
						movePicHorizontal(0 - interval);
					}
					picPane.repaint();
				} else if (e.getKeyCode() == KeyEvent.VK_PAGE_DOWN || e.getKeyCode() == KeyEvent.VK_RIGHT) {
					changePage(true);
				} else if (e.getKeyCode() == KeyEvent.VK_PAGE_UP || e.getKeyCode() == KeyEvent.VK_LEFT) {
					changePage(false);
				} else if (e.getKeyCode() == KeyEvent.VK_DOWN || e.getKeyCode() == KeyEvent.VK_SPACE
						|| (!e.isControlDown() && e.getKeyCode() == KeyEvent.VK_ENTER)) {
					moveViewDown();
				} else if (e.getKeyCode() == KeyEvent.VK_UP) {
					moveViewUp();
				} else if (e.getKeyCode() == KeyEvent.VK_F5) {
					showImage(true);
				} else if (e.getKeyCode() == KeyEvent.VK_HOME) {
					pageNo = 1;
					showImage(true);
				} else if (e.getKeyCode() == KeyEvent.VK_END) {
					pageNo = pageMap.size();
					showImage(true);
				} else if (e.getKeyCode() == KeyEvent.VK_ESCAPE) {
					exitFullScreen();
				} else if (e.isControlDown() && e.getKeyCode() == KeyEvent.VK_G) {
					gotoPage();
				} else if (e.getKeyCode() == KeyEvent.VK_M) {
					if (!isFullScreen) {
						menuBar.setVisible(!menuBar.isVisible());
					}
				} else if (e.isControlDown() && e.getKeyCode() == KeyEvent.VK_ENTER) {
					if (!isFullScreen) {
						isFullScreen = true;
						// 释放前一个frame
						frame.dispose();
						// 创建新的frame
						createFrame();
						frame.setUndecorated(true);
						menuBar.setVisible(false);
						frame.setVisible(true);
						GraphicsEnvironment ge = GraphicsEnvironment.getLocalGraphicsEnvironment();
						// 通过调用GraphicsEnvironment的getDefaultScreenDevice方法获得当前的屏幕设备了
						GraphicsDevice gd = ge.getDefaultScreenDevice();
						// 全屏设置
						gd.setFullScreenWindow(frame);
					} else {
						exitFullScreen();
					}
				}
			}
		});
		picPane.addMouseWheelListener(new MouseWheelListener() {
			@Override
			public void mouseWheelMoved(MouseWheelEvent e) {
				// 高精度滚轮一格会分成很多小事件，用precise的才准
				double rotation = e.getPreciseWheelRotation();
				if (rotation == 0) {
					rotation = e.getWheelRotation();
				}
				if (rotation == 0) {
					return;
				}
				// 正数表示滚轮向下
				wheelScroll((int) Math.round(rotation * WHEEL_SCROLL_DISTANCE));
			}
		});
		frame.getContentPane().add(picPane, BorderLayout.CENTER);
		picPane.addMouseMotionListener(new MouseMotionAdapter() {
			@Override
			public void mouseDragged(MouseEvent e) {
				int changedX = e.getPoint().x - pressedPoint.x;
				int changedY = e.getPoint().y - pressedPoint.y;
				pressedPoint = e.getPoint();
				// 拖动的时候停掉滚轮的平滑滚动，免得两个一起动
				stopSmoothScroll();
				if (continueViewItem.isSelected() && pageMap.size() > 0) {
					// 连续显示：纵向按"页码+页内偏移"滚动，横向单独处理
					movePicHorizontalContinue(changedX);
					scrollContinue(-changedY);
				} else {
					movePic(changedX, changedY);
				}
				picPane.repaint();
			}
		});
		picPane.addMouseListener(new MouseAdapter() {
			@Override
			public void mousePressed(MouseEvent e) {
				picPane.setCursor(new Cursor(Cursor.MOVE_CURSOR));
				pressedPoint = e.getPoint();
				// 按下鼠标就停掉滚轮的平滑滚动
				stopSmoothScroll();
			}

			@Override
			public void mouseReleased(MouseEvent e) {
				picPane.setCursor(new Cursor(Cursor.HAND_CURSOR));
			}

			@Override
			public void mouseClicked(MouseEvent e) {
				if (e.getButton() == MouseEvent.BUTTON1) {
					moveViewDown();
				} else if (e.getButton() == MouseEvent.BUTTON2 || e.getButton() == MouseEvent.BUTTON3) {
					moveViewUp();
				}
			}
		});
		//
		picPane.setCursor(new Cursor(Cursor.HAND_CURSOR));
		// 检查漫画更新
        new Thread(new Runnable() {

            @Override
            public void run() {
                List<RecentViewInfo> recentViews = RecentViewHelper.getRecentViews();
                List<ChannelInfo> channelList = ComicPluginEngine.getChannelList(new File("channels"));
                for (RecentViewInfo recentViewInfo : recentViews) {
                    ChannelInfo channel = null;
                    for (ChannelInfo channelInfo : channelList) {
                        if (FilenameUtils.getName(recentViewInfo.getChannelPath()).equals(channelInfo.getScriptFile().getName())) {
                            channel = channelInfo;
                            break;
                        }
                    }
                    if (channel == null) {
                        // 渠道没了，这条记录打不开，不用检查更新
                        continue;
                    }
                    comicUpdate.put(recentViewInfo.getComicId(), ComicUpdate.checking());
                    ComicPluginEngine updateSessionEngine = null;
                    try {
                        updateSessionEngine = new ComicPluginEngine();
                        updateSessionEngine.init(channel.getScriptFile());
                        ComicInfo comicInfo = updateSessionEngine.getSections(recentViewInfo.getComicId());
                        // 章节列表是倒序的，最新的一话在第一个
                        List<SectionInfo> sections = comicInfo.getSections();
                        if (sections == null || sections.isEmpty()) {
                            comicUpdate.put(recentViewInfo.getComicId(), ComicUpdate.failed("没有章节信息"));
                        } else {
                            SectionInfo latest = sections.get(0);
                            comicUpdate.put(recentViewInfo.getComicId(), ComicUpdate.latest(latest.getSectionId(), latest.getName()));
                        }
                    } catch (Exception e) {
                        comicUpdate.put(recentViewInfo.getComicId(), ComicUpdate.failed(StringUtils.defaultIfEmpty(e.getMessage(), e.getClass().getSimpleName())));
                    } finally {
                        if (updateSessionEngine != null) {
                            updateSessionEngine.close();
                        }
                    }
                }
            }
        }, "check-comic-update").start();
    }

	/**
	 * 重建「最近打开」菜单。菜单每次打开都重新建一遍，
	 * 这样后台线程查到的「最新章节」才能显示出来。
	 *
	 * 渠道经常变，以前打开过的渠道可能已经不在了（脚本被删掉或者改了名），
	 * 这种记录的菜单项禁用掉，点了打不开。
	 */
	private void refreshRecentViewMenu() {
		List<RecentViewInfo> recentViews = RecentViewHelper.getRecentViews();
		Set<String> channelScriptNames = ComicPluginEngine.getChannelScriptNames(new File("channels"));
		recentViewmenu.removeAll();
		for (final RecentViewInfo recentViewInfo : recentViews) {
			final RecentViewMenuItem recentItem = createRecentViewMenuItem(recentViewInfo, comicUpdate, channelScriptNames);
			recentItem.addActionListener(new ActionListener() {
				@Override
				public void actionPerformed(ActionEvent e) {
					openComicDialog.initRecentView(recentItem.getViewInfo());
					openComicDialog.setModal(true);
					openComicDialog.setVisible(true);
					openComic();
				}
			});
			recentViewmenu.add(recentItem);
		}
	}

	/**
	 * 建一个「最近打开」的菜单项。渠道脚本已经不在了的话，菜单项禁用掉（灰的，点不了）。
	 */
	static RecentViewMenuItem createRecentViewMenuItem(RecentViewInfo recentViewInfo, Map<String, ComicUpdate> comicUpdate,
			Set<String> channelScriptNames) {
		RecentViewMenuItem recentItem = new RecentViewMenuItem(recentViewInfo, comicUpdate);
		String scriptName = FilenameUtils.getName(recentViewInfo.getChannelPath());
		if (!channelScriptNames.contains(scriptName)) {
			// 渠道没了，这条记录打不开
			recentItem.setEnabled(false);
			recentItem.setText(recentItem.getText() + "（渠道不存在）");
			recentItem.setToolTipText("渠道脚本 " + scriptName + " 不存在，无法打开");
		}
		return recentItem;
	}

	private void movePic(int changedX, int changedY) {
		if (complexImage == null) {
			return;
		}
		movePicHorizontal(changedX);
		int y = picStartPoint.y + changedY;
		if (y < 0) {
			if (picPane.getHeight() > complexImage.getHeight(null)) {
				picStartPoint.y = 0;
			} else {
				picStartPoint.y = Math.max(y, picPane.getHeight() - complexImage.getHeight(null));
			}
		} else {
			if (picPane.getHeight() > complexImage.getHeight(null)) {
				picStartPoint.y = Math.min(y, picPane.getHeight() - complexImage.getHeight(null));
			} else {
				picStartPoint.y = 0;
			}
		}
		// 窗口大于图片，图片剧中
		if (picPane.getHeight() > complexImage.getHeight(null)) {
			picStartPoint.y = (int) ((picPane.getHeight() - complexImage.getHeight(null)) / 2.0);
		}
	}

	/**
	 * 连续显示的横向平移。窗口比图片宽的时候居中显示，不用平移。
	 */
	private void movePicHorizontalContinue(int changedX) {
		int imageWidth = continueModel.getDisplayWidth();
		if (imageWidth <= 0) {
			return;
		}
		if (picPane.getWidth() > imageWidth) {
			// 比窗口窄，居中显示就行
			picStartPoint.x = 0;
			return;
		}
		int x = picStartPoint.x + changedX;
		picStartPoint.x = x > 0 ? 0 : Math.max(x, picPane.getWidth() - imageWidth);
	}

	/** 横向移动图片，图片边界不能超出窗口 */
	private void movePicHorizontal(int changedX) {
		int imageWidth = getDisplayWidth();
		if (imageWidth <= 0) {
			return;
		}
		int x = picStartPoint.x + changedX;
		if (x < 0) {
			if (picPane.getWidth() > imageWidth) {
				picStartPoint.x = 0;
			} else {
				picStartPoint.x = Math.max(x, picPane.getWidth() - imageWidth);
			}
		} else {
			if (picPane.getWidth() > imageWidth) {
				picStartPoint.x = Math.min(x, picPane.getWidth() - imageWidth);
			} else {
				picStartPoint.x = 0;
			}
		}
		// 窗口大于图片，图片居中
		if (picPane.getWidth() > imageWidth) {
			picStartPoint.x = (int) ((picPane.getWidth() - imageWidth) / 2.0);
		}
	}

	/** 当前显示的图片宽度 */
	private int getDisplayWidth() {
		return complexImage == null ? 0 : complexImage.getWidth(null);
	}

	/**
	 * 滚轮滚动。距离累加起来，用动画慢慢走过去，比一格一格跳顺。
	 *
	 * @param distance 正数表示向下滚
	 */
	private void wheelScroll(int distance) {
		smoothScroll(distance);
	}

	/**
	 * 平滑滚动。距离累加起来，用动画慢慢走过去。
	 * 滚轮和"页加载好了要补的距离"都用它。
	 *
	 * @param distance 正数表示向下滚
	 */
	private void smoothScroll(int distance) {
		smoothScrollTarget = smoothScrollTarget + distance;
		startSmoothScroll();
	}

	/** 启动平滑滚动的动画 */
	private void startSmoothScroll() {
		if (smoothScrollTimer == null) {
			smoothScrollTimer = new javax.swing.Timer(16, new ActionListener() {
				@Override
				public void actionPerformed(ActionEvent e) {
					if (smoothScrollTarget == 0) {
						smoothScrollTimer.stop();
						return;
					}
					int step = smoothScrollTarget / 4;
					if (step > SMOOTH_SCROLL_SPEED) {
						step = SMOOTH_SCROLL_SPEED;
					}
					if (step < 0 - SMOOTH_SCROLL_SPEED) {
						step = 0 - SMOOTH_SCROLL_SPEED;
					}
					if (step == 0) {
						// 剩的不多了，直接到位
						step = smoothScrollTarget;
					}
					smoothScrollTarget = smoothScrollTarget - step;
					if (continueViewItem.isSelected() && pageMap.size() > 0) {
						scrollContinue(step);
					} else {
						// 非连续显示：往下滚内容要往上移
						movePic(0, 0 - step);
						picPane.repaint();
					}
				}
			});
		}
		if (!smoothScrollTimer.isRunning()) {
			smoothScrollTimer.start();
		}
	}

	/** 停止平滑滚动，鼠标拖动的时候用 */
	private void stopSmoothScroll() {
		smoothScrollTarget = 0;
		if (smoothScrollTimer != null && smoothScrollTimer.isRunning()) {
			smoothScrollTimer.stop();
		}
	}

	/**
	 * 画页码。贴着图片的右下角，离右边留10个像素。
	 *
	 * @param g 画笔
	 * @param text 页码文字
	 * @param right 图片右边的位置
	 * @param bottom 文字基线的位置
	 */
	private void drawPageNo(Graphics g, String text, int right, int bottom) {
		int textWidth = g.getFontMetrics().stringWidth(text);
		g.drawString(text, right - PAGE_RIGHT_GAP - textWidth, bottom);
	}

	/**
	 * 连续显示：把当前视口里的页一页页画出来。
	 * 没加载出来的页不画，下面留黑并提示正在加载，加载完直接补上，位置不会变。
	 */
	private void paintContinueView(Graphics g) {
		int paneWidth = picPane.getWidth();
		int paneHeight = picPane.getHeight();
		List<ContinuousScrollModel.VisiblePage> visible = continueModel.getVisiblePages(paneWidth, paneHeight, picStartPoint.x);
		for (ContinuousScrollModel.VisiblePage visiblePage : visible) {
			ContinuousScrollModel.Page page = visiblePage.page;
			// 只画窗口里露出来的那一块，缩放整张图太慢
			drawPage(g, visiblePage, paneWidth, paneHeight);
			g.setColor(Color.BLACK);
			g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, pageFontSize()));
			drawPageNo(g, page.pageNo + "/" + pageMap.size(), visiblePage.x + visiblePage.width,
					visiblePage.y + visiblePage.height - 10);
		}
		// 加载失败或者还有页没加载出来，提示一下
		g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 15));
		String failed = continueModel.getFailedReason();
		if (failed != null) {
			g.setColor(Color.RED);
			g.drawString(failed + "（继续滚动可重试）", 20, paneHeight - 20);
		} else {
			Integer missing = continueModel.getMissingPage();
			if (missing != null) {
				g.setColor(Color.GRAY);
				g.drawString("正在加载第" + missing + "页...", 20, paneHeight - 20);
			}
		}
	}

	/**
	 * 连续显示模式下的滚动。delta 为正表示向下滚（看下面的内容）。
	 *
	 * 滚动位置由 continueModel 以"页码+页内偏移"保存，和画了多少页无关，
	 * 所以图片加载完、页面加载完，位置都不会变，画面也就不会跳。
	 */
	private void scrollContinue(int delta) {
		updateContinueScale();
		int oldPageNo = continueModel.getCurPageNo();
		int oldOffset = continueModel.getScrollOffset();
		continueModel.scroll(delta);
		boolean moved = continueModel.getCurPageNo() != oldPageNo || continueModel.getScrollOffset() != oldOffset;
		int curPageNo = continueModel.getCurPageNo();
		if (curPageNo != pageNo) {
			pageNo = curPageNo;
			refreshTitle();
			try {
				RecentViewHelper.updateRecentView(channelInfo, comicId, comicName, sectionId, sectionName, pageNo, pageMap.size());
			} catch (Exception e) {
				logger.log(e.getMessage(), e);
			}
		}
		if (moved) {
			// 位置动了，下次到底了还能再换章
			nextChapterHandled = false;
		}
		if (continueModel.isBlockedAtEnd() && !nextChapterHandled) {
			// 已经到本章最后一页了，直接换到下一章，换章的时候有进度框
			nextChapterHandled = true;
			if (!changePage(true)) {
				// 现在换不了（正在加载），等下一次滚动再换
				nextChapterHandled = false;
			}
		}
		continueModel.preload(picPane.getHeight());
		updateContinueTitle();
		picPane.repaint();
	}

	/**
	 * 更新标题。加载中和加载失败都体现在标题上，
	 * 跟以前打开漫画时标题显示"loading"是一个做法。
	 */
	private void updateContinueTitle() {
		if (channelInfo == null) {
			return;
		}
		title.setFailedReason(continueModel.getFailedReason());
		title.setDownloadProgress(continueModel.getDownloadProgress());
		// "loading"这个状态归连续显示的模型管，"正在翻页"是翻页的时候管的，别互相冲掉
		String status = title.getStatus();
		if (status == null || STATUS_LOADING.equals(status)) {
			title.setStatus(continueModel.isLoading() ? STATUS_LOADING : null);
		}
		refreshTitle();
	}

	/**
	 * 按标题对象里的各个属性拼出标题，显示到窗口上。
	 *
	 * 标题的每一部分都有它自己的地方管，这里只管拼起来显示，
	 * 所以不管谁改标题，都不会把别的部分弄丢。
	 */
	private void refreshTitle() {
		if (frame == null) {
			return;
		}
		if (!EventQueue.isDispatchThread()) {
			// 后台线程里改的标题，交给事件线程去显示
			EventQueue.invokeLater(new Runnable() {
				@Override
				public void run() {
					refreshTitle();
				}
			});
			return;
		}
		frame.setTitle(buildTitle(getBasicTitle(), title));
	}

	/**
	 * 把标题的各个部分拼起来。
	 *
	 * @param basicTitle 基本信息：渠道、漫画、章节、页码
	 * @param title 标题的其它部分
	 * @return 拼好的标题
	 */
	static String buildTitle(String basicTitle, WindowTitle title) {
		StringBuilder sb = new StringBuilder(basicTitle);
		String failed = title.getFailedReason();
		String status = title.getStatus();
		if (StringUtils.isNotBlank(failed)) {
			// 失败了比正在做的事更重要，只显示失败的原因
			appendTitlePart(sb, failed);
		} else if (StringUtils.isNotBlank(status)) {
			appendTitlePart(sb, status);
		}
		String progress = title.getDownloadProgress();
		if (StringUtils.isNotBlank(progress)) {
			appendTitlePart(sb, progress);
		}
		String chapterProgress = title.getChapterDownloadProgress();
		if (StringUtils.isNotBlank(chapterProgress)) {
			appendTitlePart(sb, chapterProgress);
		}
		return sb.toString();
	}

	/**
	 * 往标题里加一段内容，前面加个 " - "。
	 *
	 * 前面已经有内容了才加分隔符，不然基本信息为空的时候标题会变成 " - xxx"。
	 */
	private static void appendTitlePart(StringBuilder sb, String part) {
		if (sb.length() > 0) {
			sb.append(" - ");
		}
		sb.append(part);
	}

	/** 页码文字的大小，图片缩放了文字也跟着缩放 */
	private int pageFontSize() {
		int size = (int) (24 * zoomPercent / 100.0);
		return size < 12 ? 12 : size;
	}

	/**
	 * 画一页，只画窗口里露出来的那一块。
	 *
	 * 整张缩放再画的话，放大时又慢又糊；只缩放看得见的部分，
	 * 用双三次插值，放大出来的效果跟浏览器里放大图片一样。
	 */
	static void drawPage(Graphics g, ContinuousScrollModel.VisiblePage visiblePage, int paneWidth, int paneHeight) {
		// 放大的时候默认是按像素点取样的，放大后一片马赛克。
		// 用双三次插值，跟浏览器里放大图片一个效果。
		Graphics2D g2 = (Graphics2D) g;
		g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
		g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
		ContinuousScrollModel.Page page = visiblePage.page;
		int x = visiblePage.x;
		int y = visiblePage.y;
		int width = visiblePage.width;
		int height = visiblePage.height;
		if (width <= 0 || height <= 0 || page.width <= 0 || page.height <= 0) {
			return;
		}
		// 缩放前后尺寸一样就不用算裁剪了，直接画
		if (width == page.width && height == page.height) {
			g.drawImage(page.image, x, y, width, height, null);
			return;
		}
		// 跟窗口重叠的那部分
		int interX = Math.max(x, 0);
		int interY = Math.max(y, 0);
		int interRight = Math.min(x + width, paneWidth);
		int interBottom = Math.min(y + height, paneHeight);
		if (interRight <= interX || interBottom <= interY) {
			return;
		}
		// 重叠部分换算回原图上的位置
		double scaleX = (double) width / page.width;
		double scaleY = (double) height / page.height;
		int srcX = (int) ((interX - x) / scaleX);
		int srcY = (int) ((interY - y) / scaleY);
		int srcWidth = (int) ((interRight - interX) / scaleX);
		int srcHeight = (int) ((interBottom - interY) / scaleY);
		if (srcWidth <= 0 || srcHeight <= 0) {
			return;
		}
		// drawImage这个重载是"目标区域在前、原图区域在后"，别弄反了
		g.drawImage(page.image, interX, interY, interRight, interBottom, srcX, srcY, srcX + srcWidth, srcY + srcHeight,
				null);
	}

	/**
	 * 按当前的缩放比例和"适合高度"重新显示。
	 */
	private void applyZoom() {
		if (continueViewItem.isSelected() && pageMap.size() > 0) {
			// 连续显示：改一下比例重画就行
			updateContinueScale();
			picPane.repaint();
			return;
		}
		// 单页模式：从原图重新缩放
		if (originImage != null) {
			complexImage = originImage;
			if (suiteWidthMenuItem.isSelected()) {
				scaleToHeight();
			}
			scaleByZoom();
		}
		picPane.repaint();
	}

	/** 按缩放比例把当前图片缩小或放大 */
	private void scaleByZoom() {
		if (complexImage == null || zoomPercent == 100) {
			return;
		}
		double zoom = zoomPercent / 100.0;
		int width = (int) (complexImage.getWidth(null) * zoom);
		int height = (int) (complexImage.getHeight(null) * zoom);
		if (width <= 0 || height <= 0) {
			return;
		}
		complexImage = complexImage.getScaledInstance(width, height, Image.SCALE_SMOOTH);
	}

	/** 更新连续显示的缩放比例，"适合高度"时把每页缩放到窗口高度，再乘上缩放比例 */
	private void updateContinueScale() {
		ContinuousScrollModel.Page page = continueModel.getCurPage();
		double scale = 1.0;
		if (suiteWidthMenuItem.isSelected() && page != null) {
			scale = (double) picPane.getHeight() / page.height;
		}
		continueModel.setScale(scale * zoomPercent / 100.0);
	}

	private synchronized void showImage(final boolean isNextPage) {
		if (!loading && pageMap.size() > 0) {
			loading = true;
			title.setStatus(STATUS_LOADING);
			refreshTitle();
			new Thread() {

				@Override
				public void run() {
					try {
						if (pageNo != null) {
							PageInfo pageInfo = pageMap.get(pageNo);
							if (pageInfo == null || StringUtils.isBlank(pageInfo.getPageUrl())) {
								JOptionPane.showMessageDialog(null, "没有第" + pageNo + "页的图片信息");
								return;
							}
							try {
								if (continueViewItem.isSelected()) {
									// 连续显示：定位到当前页，把这一页加载出来就能画
									continueModel.gotoPage(pageNo);
									continueModel.loadPage(pageNo);
									continueModel.preload(picPane.getHeight());
									updateContinueScale();
									picPane.repaint();
								} else {
									originImage = loadImage(pageInfo);
									complexImage = originImage;
									if (complexImage != null) {
										if(suiteWidthMenuItem.isSelected()){
											scaleToHeight();
										}
										scaleByZoom();
										picStartPoint = new Point();
										if (isNextPage) {
											// 下一页从右上角开始
											picStartPoint.x = picPane.getWidth() - complexImage.getWidth(null);
										} else {
											// 上一页从左下角开始
											picStartPoint.y = picPane.getHeight() - complexImage.getHeight(null);
										}
										movePic(0, 0);
										picPane.repaint();
									}
								}
								try {
									RecentViewHelper
											.updateRecentView(channelInfo, comicId, comicName, sectionId, sectionName, pageNo, pageMap.size());
								} catch (Exception e) {
									logger.log(e.getMessage(), e);
								}
							} catch (Exception e) {
								logger.log(e.getMessage(), e);
								complexImage = null;
								picPane.repaint();
								JOptionPane.showMessageDialog(null, "加载图片失败," + e.getMessage());
								return;
							}
						}
					} finally {
						if (continueViewItem.isSelected()) {
							// 连续显示的加载状态由 updateContinueTitle 管，别把" loading"冲掉
							updateContinueTitle();
						} else {
							// 单页模式不显示连续显示那边的失败原因和下载进度
							title.setStatus(null);
							title.setFailedReason(null);
							title.setDownloadProgress(null);
							refreshTitle();
						}
						loading = false;
					}
				}
			}.start();
		}
	}

	private String getBasicTitle() {
		if (channelInfo == null) {
			// 还没打开过漫画，基本信息没有，就只显示别的部分（比如下载进度）
			return "";
		}
		return channelInfo.getName() + " - " + StringUtils.defaultString(comicName, comicId) + " - "
				+ StringUtils.defaultString(sectionName, sectionId) + " - " + pageNo + "/" + pageMap.size();
	}

	/**
	 * 翻页。本章没有下一页了就换章。
	 *
	 * @param isNextPage true翻到下一页，false翻到上一页
	 * @return true表示这次翻页有结果（翻到了下一页、开始换章、或者已经到头了），
	 *         false表示现在翻不了（比如正在加载），过一会儿再来
	 */
	private boolean changePage(boolean isNextPage) {
		if (pageNo == null || loading || pageMap.size() == 0) {
			return false;
		}
		loading = true;
		title.setStatus(STATUS_CHANGING_PAGE);
		refreshTitle();
		int nextPageNo = isNextPage ? pageNo + 1 : pageNo - 1;
		PageInfo pageInfo = pageMap.get(nextPageNo);
		if (pageInfo != null) {
			// 本章还有下一页
			pageNo = nextPageNo;
			loading = false;
			title.setStatus(null);
			refreshTitle();
			showImage(isNextPage);
			return true;
		}
		// 本章没有下一页了，换章
		SectionInfo nextSection = getAdjacentSection(isNextPage);
		if (nextSection == null) {
			loading = false;
			if (isFullScreen) {
				exitFullScreen();
			}
			title.setStatus(null);
			refreshTitle();
			JOptionPane.showMessageDialog(frame, isNextPage ? "已是最后一章" : "已是第一章");
			return true;
		}
		// 换章要重新取页面信息，要走网络。放到后台线程取，这边弹个进度框，
		// 不然界面会卡住不动，用户在这期间乱操作也容易把状态弄乱。
		loadNextSection(nextSection, isNextPage);
		return true;
	}

	/**
	 * 换章：取相邻章节的页面信息，取到了再换。
	 *
	 * 取页面要走网络，不能在事件线程里做，不然界面会卡住不动。
	 * 这时候弹一个模态进度框，框显示期间用户没法操作主窗口，
	 * 免得翻到一半又去点别的，页码和章节对不上。
	 *
	 * @param nextSection 要换到的章节
	 * @param isNextPage true是下一章，false是上一章
	 */
	private void loadNextSection(final SectionInfo nextSection, final boolean isNextPage) {
		// 弹框之前先把平滑滚动停掉，不然框底下画面还在动
		stopSmoothScroll();
		final JDialog progress = createLoadingDialog(isNextPage ? "正在加载下一章…" : "正在加载上一章…");
		new Thread(new Runnable() {
			@Override
			public void run() {
				List<PageInfo> pages = null;
				String error = null;
				try {
					// 起了新线程，Rhino 的 Context 是跟线程走的，这里要自己进一个
					Context.enter();
					try {
						pages = picEngine.getPages(comicId, nextSection.getSectionId());
					} finally {
						Context.exit();
					}
					if (pages == null || pages.isEmpty()) {
						error = "没有页面信息";
					}
				} catch (Throwable e) {
					// 万一出了意料之外的错，也要把进度框关掉，不然窗口一直卡在那儿
					logger.log(e.getMessage(), e);
					error = e.getMessage();
				}
				final List<PageInfo> loadedPages = pages;
				final String errorMessage = error;
				EventQueue.invokeLater(new Runnable() {
					@Override
					public void run() {
						// 先把进度框关掉，再弹错误提示，免得两个框叠在一起
						progress.dispose();
						applyLoadedSection(loadedPages, errorMessage, nextSection, isNextPage);
					}
				});
			}
		}, "load-section").start();
		// 模态框在这里阻塞，返回说明已经加载完了
		progress.setVisible(true);
	}

	/**
	 * 换章的页面信息取回来了，处理结果。
	 *
	 * @param pages 取到的页面信息，失败时是null
	 * @param error 失败原因，成功时是null
	 * @param nextSection 要换到的章节
	 * @param isNextPage true是下一章，false是上一章
	 */
	private void applyLoadedSection(List<PageInfo> pages, String error, SectionInfo nextSection, boolean isNextPage) {
		if (error != null) {
			// 失败了还是停在原来这一章，用户可以再试一次
			loading = false;
			// 别自己一直重试，不然错误提示会一个接一个地弹。
			// 用户再滚一下，位置动了就会重新换章。
			nextChapterHandled = true;
			title.setStatus(null);
			refreshTitle();
			JOptionPane.showMessageDialog(frame, "获取页面信息失败 , " + error);
			return;
		}
		// 页面都拿到了再换章，中途失败就一直停在原来这一章
		pageMap.clear();
		for (PageInfo pageInfo : pages) {
			pageMap.put(pageInfo.getPageNo(), pageInfo);
		}
		sectionId = nextSection.getSectionId();
		sectionName = nextSection.getName();
		pageNo = isNextPage ? 1 : pageMap.size();
		// 换章了，缓存里还是上一章的图片，要清掉
		continueModel.setPageCount(pageMap.size());
		continueModel.reset(pageNo);
		// 页码是每一章自己的，换章了跳过的页也要重新算
		skippedPages.clear();
		// 换了新的一章，这一章看完了要重新换章
		nextChapterHandled = false;
		loading = false;
		title.setStatus(null);
		refreshTitle();
		showImage(isNextPage);
	}

	/**
	 * 某一页连续下载失败多次，问用户要不要跳过这一页。
	 *
	 * 跳过以后用一张 not found 的图代替，图片存到本地，
	 * 下次就不会再去远程下载这一页了。
	 *
	 * @param pageNo 失败的页
	 * @param failedCount 这一页连续失败了多少次
	 */
	private void onDownloadFailed(final int pageNo, int failedCount) {
		if (skippedPages.contains(pageNo)) {
			// 已经跳过过了，别再问
			return;
		}
		if (!askingSkipPages.add(pageNo)) {
			// 已经在问了，别重复弹框
			return;
		}
		// 弹框要在事件线程上
		EventQueue.invokeLater(new Runnable() {
			@Override
			public void run() {
				try {
					askSkipPage(pageNo);
				} finally {
					askingSkipPages.remove(pageNo);
				}
			}
		});
	}

	/**
	 * 问用户这一页是不是不下了。
	 */
	private void askSkipPage(int pageNo) {
		int option = JOptionPane.showConfirmDialog(frame, "第" + pageNo + "页连续下载失败多次，是否跳过这一页？\n"
				+ "跳过以后用一张 not found 的图代替，不会再去下载这一页。", "提示", JOptionPane.YES_NO_OPTION);
		if (option == JOptionPane.YES_OPTION) {
			skipPage(pageNo);
		} else {
			// 用户不想跳过，把失败次数清掉，再失败这么多次才问
			continueModel.resetFailedCount(pageNo);
		}
	}

	/**
	 * 跳过这一页：写一张 not found 的图到缓存目录，然后用它代替真正的图片。
	 *
	 * 图片已经存在本地了，下次就不会再去远程下载这一页。
	 */
	private void skipPage(int pageNo) {
		PageInfo pageInfo = pageMap.get(pageNo);
		if (pageInfo == null) {
			return;
		}
		if (isLocalPage(pageInfo)) {
			// 本地路径的图片就是用户的文件，不能拿 not found 的图覆盖掉
			logger.log("第{}页是本地文件，不能跳过", pageNo);
			continueModel.resetFailedCount(pageNo);
			return;
		}
		File cacheFile = getLocalFile(pageInfo);
		try {
			HttpHelper.writeNotFoundImage(cacheFile);
		} catch (Exception e) {
			logger.log(e.getMessage(), e);
			JOptionPane.showMessageDialog(frame, "保存 not found 图片失败，" + e.getMessage());
			continueModel.resetFailedCount(pageNo);
			return;
		}
		skippedPages.add(pageNo);
		// 让模型重新加载这一页，这次从本地读 not found 的图
		continueModel.reloadPage(pageNo);
	}

	/**
	 * 造一个模态的进度框，只有进度条，没有取消按钮。
	 *
	 * @param message 框上显示的字
	 * @return 进度框，调用方负责关掉它
	 */
	private JDialog createLoadingDialog(String message) {
		JDialog dialog = new JDialog(frame, message, true);
		dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
		JPanel panel = new JPanel(new BorderLayout(10, 10));
		panel.setBorder(BorderFactory.createEmptyBorder(15, 20, 15, 20));
		panel.add(new JLabel(message), BorderLayout.NORTH);
		JProgressBar progressBar = new JProgressBar();
		progressBar.setIndeterminate(true);
		panel.add(progressBar, BorderLayout.CENTER);
		dialog.setContentPane(panel);
		dialog.pack();
		dialog.setResizable(false);
		dialog.setLocationRelativeTo(frame);
		return dialog;
	}

	private Image loadImage(PageInfo pageInfo) throws IOException {
		return loadImage(pageInfo, true);
	}

	/** 这一页在本地对应的文件，本地路径就是图片本身，远程地址对应缓存目录里的文件 */
	private File getLocalFile(PageInfo pageInfo) {
		if (isLocalPage(pageInfo)) {
			return new File(pageInfo.getPageUrl());
		}
		return new File(System.getProperty("user.home") + "/.comic-view/cache/img/" + channelInfo.getName() + "/" + comicId + "/"
				+ sectionId + "/" + StringUtils.defaultIfBlank(pageInfo.getFilename(), FilenameUtils.getName(pageInfo.getPageUrl())));
	}

	/**
	 * 这一页是不是本地文件。本地文件 c:/xxx 或者 /xx/xx xxx/xxx
	 */
	private static boolean isLocalPage(PageInfo pageInfo) {
		String pageUrl = pageInfo.getPageUrl();
		return pageUrl.charAt(1) == ':' || pageUrl.indexOf(':') == -1;
	}

	/**
	 * 读本地缓存的图片。
	 *
	 * 文件如果没下完整（下载中途断掉留下的），读的时候会报EOFException这类错。
	 * 这时把文件删了，下次才会重新下载；不删的话会一直读这个坏文件，永远自动恢复不了。
	 */
	static Image readCachedImage(File cacheFile) throws IOException {
		try {
			Image image = ImageIO.read(cacheFile);
			if (image == null) {
				deleteCacheFile(cacheFile);
				throw new IOException("缓存文件损坏，读不出来:" + cacheFile);
			}
			return image;
		} catch (IOException e) {
			// 损坏的文件删掉，这样才能重新下载
			deleteCacheFile(cacheFile);
			throw e;
		}
	}

	/** 删掉损坏的缓存文件 */
	private static void deleteCacheFile(File cacheFile) {
		if (cacheFile.exists() && !cacheFile.delete()) {
			logger.log("删除损坏的缓存文件失败 {}", cacheFile);
		}
	}

	/**
	 * 加载图片。
	 *
	 * @param showError 加载失败时是否弹窗，后台预加载时传 false，避免在非事件线程弹窗
	 */
	private Image loadImage(PageInfo pageInfo, boolean showError) throws IOException {
		Image img = null;
		if (isLocalPage(pageInfo)) {
			img = ImageIO.read(new File(pageInfo.getPageUrl()));
		} else {
			// 缓存
			File cacheFile = getLocalFile(pageInfo);
			if (cacheFile.exists()) {
				img = readCachedImage(cacheFile);
			} else {
				if (!cacheFile.getParentFile().exists()) {
					cacheFile.getParentFile().mkdirs();
				}
				// 预加载会同时下载多页，HttpClient 本身是线程安全的，不用串行，
				// 否则一页超时会把其它页都堵住
				picEngine.loadRemoteImage(comicId, sectionId, pageInfo.getPageNo(), pageInfo.getPageUrl());
				if (cacheFile.exists()) {
					// 刚下好的文件也可能不完整，读不出来就删掉，下次重新下
					img = readCachedImage(cacheFile);
				} else if (showError) {
					JOptionPane.showMessageDialog(null, "加载图片失败");
				}
			}
		}
		return img;
	}

	private void moveViewDown() {
		if (complexImage != null) {
			if (continueViewItem.isSelected() && pageMap.size() > 0) {
				// 连续显示：按页滚动，翻到本章最后一页就换到下一章
				if (continueModel.isAtBottom()) {
					changePage(true);
				} else {
					scrollContinue((int) (picPane.getHeight() * 0.9));
				}
				picPane.repaint();
				return;
			}
			if (complexImage.getHeight(null) + picStartPoint.y > picPane.getHeight()) {
				// 没有到底,往下翻3/4个高度
				movePic(0, 0 - (int) (picPane.getHeight() * 0.9));
				picPane.repaint();
			} else if (picStartPoint.x < 0) {
				// 到底了，没在最左边，往左翻3/4个宽度
				picStartPoint.y = 0;
				movePic((int) (picPane.getWidth() * 0.9), 0);
				picPane.repaint();
			} else if (pageNo != null && pageNo >= pageMap.size()) {
				// 本章最后一页了，直接换到下一章，换章的时候有进度框
				changePage(true);
			} else {
				// 本页看完了，下一页
				changePage(true);
			}
		}
	}

	/**
	 * 章节列表。优先用弹出窗口里的，窗口里没有再自己取一次。
	 */
	private List<SectionInfo> getSectionList() {
		List<SectionInfo> sections = openComicDialog.getSections();
		if (sections != null && sections.size() > 0) {
			return sections;
		}
		if (sectionList == null || sectionList.size() == 0) {
			try {
				sectionList = picEngine.getSections(comicId).getSections();
			} catch (Exception e) {
				logger.log(e.getMessage(), e);
			}
		}
		return sectionList;
	}

	/**
	 * 找当前章节相邻的章节。
	 *
	 * @param isNext true找下一章，false找上一章
	 * @return 相邻的章节，没有了返回null
	 */
	private SectionInfo getAdjacentSection(boolean isNext) {
		return getAdjacentSection(getSectionList(), sectionId, isNext);
	}

	/**
	 * 根据章节列表找相邻的章节。
	 * 章节列表是倒序的（最新的一话在最前面），所以下一章在列表里是往前一个。
	 *
	 * @param sections 章节列表
	 * @param sectionId 当前章节
	 * @param isNext true找下一章，false找上一章
	 * @return 相邻的章节，没有了返回null
	 */
	static SectionInfo getAdjacentSection(List<SectionInfo> sections, String sectionId, boolean isNext) {
		if (sections == null || sections.size() == 0) {
			return null;
		}
		int index = -1;
		for (int i = 0; i < sections.size(); i++) {
			if (StringUtils.equals(sections.get(i).getSectionId(), sectionId)) {
				index = i;
				break;
			}
		}
		if (index < 0) {
			return null;
		}
		int next = isNext ? index - 1 : index + 1;
		if (next < 0 || next >= sections.size()) {
			return null;
		}
		return sections.get(next);
	}

	private void openComic() {
		if (openComicDialog.getPageInfo() != null && openComicDialog.getPageInfo().size() > 0) {
			initPicEngine(openComicDialog.getChannelInfo().getScriptFile());
			pageMap.clear();
			for (PageInfo pageInfo : openComicDialog.getPageInfo()) {
				pageMap.put(pageInfo.getPageNo(), pageInfo);
			}
			comicId = openComicDialog.getComicId();
			comicName = openComicDialog.getComicName();
			sectionId = openComicDialog.getSectionId();
			sectionName = openComicDialog.getSectionName();
			pageNo = openComicDialog.getPageNo();
			channelInfo = openComicDialog.getChannelInfo();
			sectionList = null;
			picStartPoint.y = 0;
			// 新章节，重新建一个滚动模型，缓存清空
			continueModel = newContinueModel(pageMap.size());
			// 换漫画了，跳过的页重新算
			skippedPages.clear();
			continueModel.setSeamless(seamlessViewItem.isSelected());
			continueModel.setContinuousDownload(continuousDownloadItem.isSelected());
			showImage(true);
		}
	}

	private void exitFullScreen() {
		if (isFullScreen) {
			isFullScreen = false;
			// 释放前一个frame
			frame.dispose();
			// 创建新的frame
			createFrame();
			if (complexImage != null) {
				refreshTitle();
			}
			frame.setVisible(true);
		}
	}

	private void moveViewUp() {
		if (complexImage != null) {
			if (continueViewItem.isSelected() && pageMap.size() > 0) {
				// 连续显示：按页滚动，翻到本章第一页才换章
				if (continueModel.isAtTop()) {
					changePage(false);
				} else {
					scrollContinue(0 - (int) (picPane.getHeight() * 0.9));
				}
				picPane.repaint();
				return;
			}
			if (picStartPoint.y < 0) {
				// 没有到最上面,往上翻3/4个高度
				movePic(0, (int) (picPane.getHeight() * 0.9));
				picPane.repaint();
			} else if (complexImage.getWidth(null) + picStartPoint.x > picPane.getWidth()) {
				// 到最上面，没在最右边，往右翻3/4个宽度,移动到右上
				movePic(0 - (int) (picPane.getWidth() * 0.9), 0 - complexImage.getHeight(null));
				picPane.repaint();
			} else {
				// 本页看完了，上一页
				changePage(false);
			}
		}
	}

	private void gotoPage() {
		if (!isFullScreen) {
			if (channelInfo != null) {
				String page = JOptionPane.showInputDialog("请输入跳转的页码" + pageNo + "/" + pageMap.size());
				if (StringUtils.isNotBlank(page)) {
					int pageIndex = Integer.parseInt(page);
					if (pageIndex < 1) {
						pageIndex = 1;
					} else if (pageIndex > pageMap.size()) {
						pageIndex = pageMap.size();
					}
					pageNo = pageIndex;
					showImage(true);
				}
			} else {
				JOptionPane.showMessageDialog(null, "没有打开的漫画");
			}
		}
	}

	private void scaleToHeight() {
		double heightRadio = (double)complexImage.getHeight(null)/picPane.getHeight();
		int scaledWidth = (int) (complexImage.getWidth(null)/heightRadio);
		complexImage = complexImage.getScaledInstance(scaledWidth, picPane.getHeight(), Image.SCALE_SMOOTH);
	}

	private void initPicEngine(File scriptFile) {
        // 清理掉以前的引擎
        if (picEngine != null) {
            picEngine.close();
            picEngine = null;
        }
        try {
            picEngine = new ComicPluginEngine();
            picEngine.init(scriptFile);
        } catch (IOException e1) {
            logger.log(e1.getMessage(), e1);
            JOptionPane.showMessageDialog(null, "打开脚本失败," + e1.getMessage());
            return;
        }
    }

}
