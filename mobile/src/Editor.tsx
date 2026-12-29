import { t } from './language';
import { View } from 'react-native';
import { Btn, Header, Picture, Row, sand } from './ui';

export type Draft = { source: string; full: boolean; images: string[] };

export function Editor({
  draft,
  back,
  confirm,
}: {
  draft: Draft;
  back: () => void;
  confirm: (d: Draft) => void;
}) {
  return (
    <>
      <Header title={t('Импорт фото')} back={back} />
      <View style={{ flex: 1, gap: 16, padding: 16 }}>
        <View
          testID="import-preview"
          style={{
            flex: 1,
            backgroundColor: sand,
            borderRadius: 14,
            padding: 10,
            flexDirection: 'row',
            gap: 5,
          }}
        >
          {draft.images.map((file, index) => (
            <View key={file} testID={'import-page-' + index} style={{ flex: 1 }}>
              <Picture name={file} />
            </View>
          ))}
        </View>
        <Row>
          <Btn label={t('Отмена')} on={back} />
          <Btn testID="save-edit" wide primary label={t('Сохранить')} on={() => confirm(draft)} />
        </Row>
      </View>
    </>
  );
}
