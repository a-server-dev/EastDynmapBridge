// EastDynmapBridge: ほかのサーバーにいる人を、Dynmap のプレイヤー一覧に「名前 (サーバー名)」で並べる部品。
// configuration.txt の components に次を足すと読み込まれる:
//   - class: org.dynmap.ClientComponent
//     type: remoteplayers
//     # interval: 5                                # 読み直す間隔（秒）
//     # url: eastdynmapbridge/remoteplayers.json         # 一覧の場所（web フォルダーから）
// このファイルは EastDynmapBridge が起動のたびに置き直すので、直接書き換えないこと。
componentconstructors['remoteplayers'] = function(dynmap, configuration) {
	var url = configuration.url || 'eastdynmapbridge/remoteplayers.json';
	var interval = Math.max(2, Number(configuration.interval) || 5) * 1000;
	var items = {};          // 名前 -> 一覧の <li>
	var serverTime = null;   // Dynmap のサーバーの時刻（ミリ秒）。一覧が古くないかを比べる
	var localCount = null;   // Dynmap のサーバーにいる人数（Dynmap が知らせてくる）
	var remoteCount = 0;     // ほかのサーバーにいる人数（一覧に並べた数）

	// 見出しの「Players [人数/最大]」の人数に、ほかのサーバーの人も足す。
	// Dynmap は更新のたびに自分の人数で書き直すので、そのあと（worldupdated）に書き直す
	function updateCount() {
		if (!dynmap.playerfield || localCount === null) {
			return;
		}
		dynmap.playerfield.text(dynmap.options['msg-players'] + ' [' + (localCount + remoteCount) + '/' + dynmap.options.maxcount + ']');
	}

	$(dynmap).bind('worldupdated', function(event, update) {
		if (update && update.timestamp) {
			serverTime = Number(update.timestamp);
		}
		if (update && update.currentcount !== undefined) {
			localCount = Number(update.currentcount) || 0;
			updateCount();
		}
	});

	function makeItem(p) {
		var icon = $('<span/>').addClass('playerIcon')
			.append($('<img/>').attr({ src: 'images/player_face.png' }));
		// 名前とサーバー名は text で入れる（HTML として解釈させない）
		var label = $('<a/>').attr({ href: '#', title: p.server })
			.text(p.name + ' (' + p.server + ')')
			.click(function(e) { e.preventDefault(); });
		var li = $('<li/>').addClass('player remoteplayer otherworld').append(icon).append(label);
		if (dynmap.options.showplayerfacesinmenu && typeof getMinecraftHead === 'function') {
			getMinecraftHead(p.name, 16, function(head) {
				$('img', icon).remove();
				$(head).appendTo(icon);
			});
		}
		return li;
	}

	function render(players) {
		if (!dynmap.playerlist) {
			return;
		}
		var keep = {};
		$.each(players, function(i, p) {
			if (!p || typeof p.name !== 'string' || typeof p.server !== 'string') {
				return;
			}
			var key = p.name.toLowerCase();
			keep[key] = true;
			var li = items[key];
			if (li && li.data('server') === p.server && $.contains(document, li[0])) {
				return;
			}
			if (li) {
				li.remove();
			}
			li = makeItem(p).data('server', p.server);
			items[key] = li;
			// Dynmap の本来のプレイヤーの後ろに並べる
			li.appendTo(dynmap.playerlist);
		});
		$.each(items, function(key, li) {
			if (!keep[key]) {
				li.remove();
				delete items[key];
			}
		});
		remoteCount = Object.keys(items).length;
		updateCount();
	}

	function poll() {
		$.ajax({ url: url, dataType: 'json', cache: false, timeout: interval })
			.done(function(data) {
				var players = (data && $.isArray(data.players)) ? data.players : [];
				// ロビー（このプラグインのサーバー）が落ちて書き直されなくなった一覧は出さない
				if (serverTime && data && data.updated && serverTime - Number(data.updated) > (Number(data.ttl) || 30000)) {
					players = [];
				}
				render(players);
			})
			.fail(function() {
				// 一覧が読めないときは、古いものを残さない
				render([]);
			})
			.always(function() {
				setTimeout(poll, interval);
			});
	}

	poll();
};
